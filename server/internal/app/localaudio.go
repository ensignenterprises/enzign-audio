package app

import (
	"cmp"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/ebooks"
	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/localaudio"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/playlists"
	"github.com/ensignenterprises/enzign-audio/server/internal/profiles"
	"github.com/ensignenterprises/enzign-audio/server/internal/progress"
)

// ErrLocalAudioImported means the server already holds an import.
var ErrLocalAudioImported = localaudio.ErrAlreadyImported

// LocalAudioImported reports whether database already holds an import.
func LocalAudioImported(ctx context.Context, database *db.DB) (bool, error) {
	return localaudio.Imported(ctx, database)
}

// ErrLocalAudioIsServer means -from names this server's own database.
var ErrLocalAudioIsServer = errors.New("-from is this server's own database; give Local Audio's app.db")

// CheckLocalAudioSource refuses a Local Audio path that is this server's
// database under another name (a symlink or hard link), before either is
// opened. A missing file is left for the open to report.
func CheckLocalAudioSource(from, dbPath string) error {
	a, errA := os.Stat(from)
	b, errB := os.Stat(dbPath)
	if errA == nil && errB == nil && os.SameFile(a, b) {
		return ErrLocalAudioIsServer
	}
	return nil
}

// Mount maps a folder as Local Audio saw it to this server's view of it.
type Mount = localaudio.Mount

// LocalAudioImport configures planning an import from Local Audio (ADR 0013).
type LocalAudioImport struct {
	// From is Local Audio's database file (app.db). It is copied, never written.
	From string
	// Mounts maps folders as Local Audio saw them to this server's view.
	Mounts []Mount
	// People names the accounts to carry over. Empty selects all.
	People []string
	// WorkDir receives the database copy, unmatched.csv and, when writing,
	// a snapshot of this server's database and bookmarks.json.
	WorkDir string
	// Replace redoes an earlier import (WriteLocalAudioImport only).
	Replace bool
}

// PlanLocalAudioImport plans an import into database and writes a summary to
// out and the unmatched items to WorkDir/unmatched.csv. It writes nothing to
// either database. The library must already be scanned.
func PlanLocalAudioImport(ctx context.Context, database *db.DB, opts LocalAudioImport, out io.Writer) (localaudio.Plan, error) {
	files, err := library.TrackFiles(ctx, database)
	if err != nil {
		return localaudio.Plan{}, fmt.Errorf("read library index: %w", err)
	}
	if len(files) == 0 {
		return localaudio.Plan{}, errors.New("the library is empty: configure ENZIGN_AUDIO_LIBRARY and let a scan finish first")
	}
	tracks := make([]localaudio.Track, len(files))
	for i, f := range files {
		tracks[i] = localaudio.Track(f)
	}
	src, err := localaudio.OpenSource(ctx, opts.From, opts.WorkDir)
	if err != nil {
		return localaudio.Plan{}, err
	}
	defer func() { _ = src.Close() }()
	plan, err := localaudio.Build(ctx, src, tracks, localaudio.Options{Mounts: opts.Mounts, People: opts.People})
	if err != nil {
		return localaudio.Plan{}, err
	}
	report := filepath.Join(opts.WorkDir, "unmatched.csv")
	if err := localaudio.WriteUnmatched(report, plan.Unmatched); err != nil {
		return localaudio.Plan{}, fmt.Errorf("write %s: %w", report, err)
	}
	return plan, localaudio.WriteSummary(out, plan)
}

// NewLocalAudioWorkDir creates a new folder for one import run, named after
// now. Each run gets its own folder, even two in the same second, so a run
// never overwrites another's files.
func NewLocalAudioWorkDir(dataDir string, now time.Time) (string, error) {
	imports := filepath.Join(dataDir, "imports")
	if err := os.MkdirAll(imports, 0o700); err != nil {
		return "", err
	}
	return os.MkdirTemp(imports, "local-audio-"+now.UTC().Format("20060102T150405Z")+"-")
}

// WriteLocalAudioImport stores plan in database in one transaction, after
// saving a snapshot of database in WorkDir, and prints what each person got
// and how to pair them. database must come from db.OpenCurrentWritable.
// Local Audio's database is never opened here.
func WriteLocalAudioImport(ctx context.Context, database *db.DB, plan localaudio.Plan, opts LocalAudioImport, out io.Writer) error {
	files, err := library.TrackFiles(ctx, database)
	if err != nil {
		return fmt.Errorf("read library index: %w", err)
	}
	lib := localaudio.Library{Durations: make(map[string]int64, len(files))}
	for _, f := range files {
		lib.Durations[f.ID] = f.DurationMS
	}
	if lib.AlbumTracks, lib.BookTracks, err = library.TrackOrder(ctx, database); err != nil {
		return fmt.Errorf("read library order: %w", err)
	}
	// Write checks again inside its transaction; this only refuses early.
	if imported, err := localaudio.Imported(ctx, database); err != nil || (imported && !opts.Replace) {
		return cmp.Or(err, ErrLocalAudioImported)
	}
	if err := localaudio.ExportArchive(ctx, opts.WorkDir, filepath.Dir(opts.From), plan.People); err != nil {
		return fmt.Errorf("preserve Local Audio data before import: %w", err)
	}
	snapshot := filepath.Join(opts.WorkDir, "enzign-audio-before-import.db")
	if err := database.Snapshot(ctx, snapshot); err != nil {
		return fmt.Errorf("snapshot this server's database: %w", err)
	}
	written, err := localaudio.Write(ctx, database, plan, localaudio.WriteOptions{
		Replace:          opts.Replace,
		Profiles:         importProfiles{},
		Library:          lib,
		MaxPlaylistItems: playlists.MaxItems,
		MaxRecents:       progress.MaxRecents,
		BookmarksPath:    filepath.Join(opts.WorkDir, "bookmarks.json"),
	})
	if err != nil {
		return err
	}
	if _, err := fmt.Fprintf(out, "Keep the private export archive at %s. Archived voices are inactive.\n", filepath.Join(opts.WorkDir, "local-audio.zip")); err != nil {
		return err
	}
	return writeImported(out, written, snapshot)
}

// importProfiles creates the import's profiles through internal/profiles.
type importProfiles struct{}

func (importProfiles) Ensure(ctx context.Context, tx *db.Tx, name string, admin bool, createdAtMS int64) (string, bool, bool, error) {
	role := profiles.Member
	if admin {
		role = profiles.Admin
	}
	p, created, err := profiles.EnsureTx(ctx, tx, name, role, time.UnixMilli(createdAtMS))
	return p.ID, p.Role == profiles.Admin, created, err
}

func writeImported(out io.Writer, written []localaudio.Written, snapshot string) error {
	b := &strings.Builder{}
	b.WriteString("\nImported:\n")
	for _, w := range written {
		role, profile := "member", "new profile"
		if w.Admin {
			role = "admin"
		}
		if !w.Created {
			profile = "existing profile"
		}
		fmt.Fprintf(b, "  %s (%s, %s): %d favorites, %d playlists (%d tracks), %d progress, %d recents; %d bookmarks exported\n",
			w.Name, role, profile, w.Favorites, w.Playlists, w.PlaylistTracks, w.Progress, w.Recents, w.Bookmarks)
		if w.Admin && !w.SourceAdmin {
			fmt.Fprintf(b, "    already an admin here, so stays an admin (a listener in Local Audio)\n")
		}
		if w.Dropped > 0 {
			fmt.Fprintf(b, "    %d items left out: past this server's limits, or older than what the profile already had\n", w.Dropped)
		}
	}
	fmt.Fprintf(b, "\nSpoken bookmarks were imported. All matched bookmarks are also in bookmarks.json.\n"+
		"This server's database before the import: %s\n", snapshot)
	b.WriteString("\nStart the server, then pair each person's phone (add -home-only for home-network access only):\n")
	for _, w := range written {
		fmt.Fprintf(b, "  enzign-audio pair -profile %s\n", shellQuote(w.Name))
	}
	_, err := io.WriteString(out, b.String())
	return err
}

// shellQuote quotes s for a POSIX shell.
func shellQuote(s string) string {
	return "'" + strings.ReplaceAll(s, "'", `'\''`) + "'"
}

// ImportEbooks restores books from a private Local Audio archive to a shared shelf.
func ImportEbooks(ctx context.Context, archive, dir string) (int, int, error) {
	return ebooks.ImportArchive(ctx, archive, dir)
}
