package app

import (
	"context"
	"errors"
	"fmt"
	"io"
	"path/filepath"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/localaudio"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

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
	// WorkDir receives the database copy and unmatched.csv.
	WorkDir string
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

// LocalAudioWorkDir is where an import run keeps its files.
func LocalAudioWorkDir(dataDir string, now time.Time) string {
	return filepath.Join(dataDir, "imports", "local-audio-"+now.UTC().Format("20060102T150405Z"))
}
