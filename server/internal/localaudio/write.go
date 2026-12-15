package localaudio

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"slices"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// ErrAlreadyImported means this server already holds an import.
var ErrAlreadyImported = errors.New("localaudio: this server already holds a Local Audio import; " +
	"run again with -replace to redo it, which is only safe before anyone uses Enzign Archive")

// ErrSameProfile means two selected accounts would share one profile.
var ErrSameProfile = errors.New("localaudio: two accounts would become the same profile")

// ErrReplaceNarrower means -replace would drop people an earlier import
// carried over.
var ErrReplaceNarrower = errors.New("localaudio: the earlier import carried over people this run doesn't select; " +
	"select the same people with -people to replace it")

// Profiles creates or reuses the profile an account becomes, inside the
// import's transaction. An existing admin is never demoted, so admin reports
// the profile's role after the call.
type Profiles interface {
	Ensure(ctx context.Context, tx *db.Tx, name string, admin bool, createdAtMS int64) (id string, isAdmin, created bool, err error)
}

// Library is what writing needs from this server's library.
type Library struct {
	AlbumTracks, BookTracks map[string][]string // in play order
	Durations               map[string]int64    // track ID -> ms
}

// WriteOptions configure Write.
type WriteOptions struct {
	// Replace deletes the rows an earlier import inserted, then imports
	// again. Profiles, their devices and rows they had before stay.
	Replace          bool
	Profiles         Profiles
	Library          Library
	MaxPlaylistItems int
	MaxRecents       int
	// BookmarksPath receives a copy of all bookmarks including music. It appears only after the
	// import commits.
	BookmarksPath string
}

// Written is what Write stored for one person. Counts are rows the person
// has from the import afterwards: a newer position or favorite they already
// had counts, an older one replaced by the import counts too.
type Written struct {
	Name, ProfileID string
	// Admin is the profile's role now; SourceAdmin is Local Audio's.
	Admin, SourceAdmin, Created bool
	Favorites                   int
	Playlists                   int
	PlaylistTracks              int
	Progress                    int
	Recents                     int
	Bookmarks                   int // exported, spoken bookmarks also stored
	Dropped                     int // playlist tracks and recents past this server's limits, or kept newer
}

// Write stores plan in database in one transaction: one profile per person,
// with favorites, playlists (albums and books expanded into their tracks,
// order kept), progress and recents. All bookmarks also go to opts.BookmarksPath. It
// refuses to run twice unless opts.Replace is set.
func Write(ctx context.Context, database *db.DB, plan Plan, opts WriteOptions) (_ []Written, retErr error) {
	tx, err := database.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	s := sink{tx: tx}
	prior, found, err := s.marker(ctx)
	if err != nil {
		return nil, fmt.Errorf("check for an earlier import: %w", err)
	}
	if found && !opts.Replace {
		return nil, ErrAlreadyImported
	}
	if found {
		if err := s.clear(ctx, prior.Rows); err != nil {
			return nil, fmt.Errorf("clear the earlier import: %w", err)
		}
	}
	// Admins first, so members always have an admin to join.
	people := slices.Clone(plan.People)
	slices.SortStableFunc(people, func(a, b Person) int {
		if a.Account.Admin == b.Account.Admin {
			return 0
		}
		if a.Account.Admin {
			return -1
		}
		return 1
	})
	var out []Written
	marks := []exportedBookmark{}
	owner := map[string]string{}
	var mark importMarker
	for _, p := range people {
		id, isAdmin, created, err := opts.Profiles.Ensure(ctx, tx, p.Account.Name, p.Account.Admin, p.Account.CreatedAtMS)
		if err != nil {
			return nil, fmt.Errorf("profile for %s: %w", p.Account.Name, err)
		}
		if other, dup := owner[id]; dup {
			return nil, fmt.Errorf("%w: %s and %s", ErrSameProfile, other, p.Account.Name)
		}
		owner[id] = p.Account.Name
		w, rows, err := writePerson(ctx, s, id, p, opts)
		if err != nil {
			return nil, fmt.Errorf("data for %s: %w", p.Account.Name, err)
		}
		w.Admin, w.Created = isAdmin, created
		for _, b := range p.Bookmarks {
			if b.Target.Kind == TargetBook {
				key, err := s.bookmark(ctx, id, b)
				if err != nil {
					return nil, fmt.Errorf("import spoken bookmark: %w", err)
				}
				rows.Bookmarks = append(rows.Bookmarks, key)
			}
			marks = append(marks, exportedBookmark{Profile: p.Account.Name, ProfileID: id, Kind: b.Target.Kind, ItemID: b.Target.ID,
				TrackID: b.Target.TrackID, OffsetMS: b.Target.OffsetMS, Label: b.Label, Note: b.Note, CreatedAtMS: b.CreatedAtMS})
		}
		out = append(out, w)
		mark.Rows = append(mark.Rows, rows)
	}
	for _, r := range prior.Rows {
		if _, kept := owner[r.ProfileID]; !kept {
			return nil, ErrReplaceNarrower
		}
	}
	// Stage the export, and publish it only once the import has committed.
	// writeBookmarks never touches a file it didn't create.
	staged := opts.BookmarksPath + ".partial"
	if err := writeBookmarks(staged, marks); err != nil {
		return nil, fmt.Errorf("export bookmarks: %w", err)
	}
	if err := s.setMarker(ctx, mark); err != nil {
		return nil, errors.Join(err, removeStaged(staged))
	}
	if err := tx.Commit(); err != nil {
		return nil, errors.Join(err, removeStaged(staged))
	}
	if err := os.Rename(staged, opts.BookmarksPath); err != nil {
		return out, fmt.Errorf("the import is saved, but its bookmarks stayed in %s: %w", staged, err)
	}
	return out, nil
}

func removeStaged(path string) error {
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return nil
}

func writePerson(ctx context.Context, s sink, profileID string, p Person, opts WriteOptions) (Written, importedRows, error) {
	w := Written{Name: p.Account.Name, ProfileID: profileID, SourceAdmin: p.Account.Admin, Bookmarks: len(p.Bookmarks)}
	rows := importedRows{ProfileID: profileID}

	favorites := map[Target]int64{}
	for _, f := range p.Favorites {
		key := Target{Kind: f.Target.Kind, ID: f.Target.ID}
		if at, ok := favorites[key]; !ok || f.CreatedAtMS < at {
			favorites[key] = f.CreatedAtMS
		}
	}
	for t, at := range favorites {
		inserted, err := s.favorite(ctx, profileID, t.Kind, t.ID, at)
		if err != nil {
			return w, rows, err
		}
		if inserted {
			rows.Favorites = append(rows.Favorites, rowKey{t.Kind, t.ID})
		}
	}
	w.Favorites = len(favorites)

	for _, pl := range p.Playlists {
		var tracks []string
		for _, t := range pl.Items {
			tracks = append(tracks, opts.Library.expand(t)...)
		}
		if len(tracks) > opts.MaxPlaylistItems {
			w.Dropped += len(tracks) - opts.MaxPlaylistItems
			tracks = tracks[:opts.MaxPlaylistItems]
		}
		id, err := s.playlist(ctx, profileID, playlistName(pl.Name), pl.CreatedAtMS, pl.UpdatedAtMS, tracks)
		if err != nil {
			return w, rows, err
		}
		rows.Playlists = append(rows.Playlists, id)
		w.Playlists++
		w.PlaylistTracks += len(tracks)
	}

	positions := map[Target]progressRow{}
	for _, x := range p.Progress {
		row, ok := opts.Library.progress(x)
		key := Target{Kind: row.kind, ID: row.itemID}
		if old, seen := positions[key]; ok && (!seen || row.updatedAtMS > old.updatedAtMS) {
			positions[key] = row
		}
	}
	for _, row := range positions {
		inserted, applied, err := s.progress(ctx, profileID, row)
		if err != nil {
			return w, rows, err
		}
		if inserted {
			rows.Progress = append(rows.Progress, rowKey{row.kind, row.itemID})
		}
		if applied {
			w.Progress++
		} else {
			w.Dropped++
		}
	}

	played := map[Target]int64{}
	for _, r := range p.Recents {
		key := Target{Kind: r.Target.Kind, ID: r.Target.ID}
		played[key] = max(played[key], r.PlayedAtMS)
	}
	recents := make([]Recent, 0, len(played))
	for t, at := range played {
		recents = append(recents, Recent{Target: t, PlayedAtMS: at})
	}
	slices.SortFunc(recents, func(a, b Recent) int {
		return cmp.Or(cmp.Compare(b.PlayedAtMS, a.PlayedAtMS), cmp.Compare(a.Target.Kind, b.Target.Kind), cmp.Compare(a.Target.ID, b.Target.ID))
	})
	// Add new recents only while the profile is under the limit, so the
	// import never pushes out history the profile already had.
	room, err := s.recentRoom(ctx, profileID, opts.MaxRecents)
	if err != nil {
		return w, rows, err
	}
	for _, r := range recents {
		inserted, kept, err := s.recent(ctx, profileID, r.Target.Kind, r.Target.ID, r.PlayedAtMS, room > 0)
		if err != nil {
			return w, rows, err
		}
		if inserted {
			rows.Recents = append(rows.Recents, rowKey{r.Target.Kind, r.Target.ID})
			room--
		}
		if kept {
			w.Recents++
		} else {
			w.Dropped++
		}
	}
	return w, rows, nil
}

// expand turns a playlist item into tracks: an album or book becomes all
// its tracks in play order.
func (l Library) expand(t Target) []string {
	switch t.Kind {
	case TargetAlbum:
		return l.AlbumTracks[t.ID]
	case TargetBook:
		return l.BookTracks[t.ID]
	default:
		return []string{t.ID}
	}
}

// progress turns a planned position into a row: a track's position is in
// the track, a book's is a part and an offset in it. The duration is the
// track's, as apps report it.
func (l Library) progress(x Progress) (progressRow, bool) {
	row := progressRow{kind: x.Target.Kind, itemID: x.Target.ID, trackID: x.Target.ID, positionMS: x.PositionMS,
		rate: x.Rate, hidden: x.Hidden, updatedAtMS: x.UpdatedAtMS}
	switch x.Target.Kind {
	case TargetTrack:
	case TargetBook:
		row.trackID, row.positionMS = x.Target.TrackID, x.Target.OffsetMS
	default:
		return row, false
	}
	if row.trackID == "" {
		return row, false
	}
	row.positionMS = max(0, row.positionMS)
	if d := l.Durations[row.trackID]; d > 0 {
		row.durationMS = &d
	}
	if row.rate == 0 {
		row.rate = 1
	}
	row.rate = min(max(row.rate, 0.25), 4)
	if x.Finished {
		at := cmp.Or(x.FinishedAtMS, x.UpdatedAtMS)
		row.finishedAtMS = &at
	}
	return row, true
}

// playlistName fits a Local Audio playlist name to this server's rules:
// 1 to 100 characters, no control characters.
func playlistName(name string) string {
	name = strings.ToValidUTF8(name, "�")
	name = strings.TrimSpace(strings.Map(func(r rune) rune {
		if unicode.IsControl(r) {
			return ' '
		}
		return r
	}, name))
	if utf8.RuneCountInString(name) > 100 {
		name = strings.TrimSpace(string([]rune(name)[:100]))
	}
	return cmp.Or(name, "Playlist")
}

// exportedBookmark is a spoken bookmark in the export archive.
type exportedBookmark struct {
	Profile     string `json:"profile"`
	ProfileID   string `json:"profile_id"`
	Kind        string `json:"kind"`
	ItemID      string `json:"item_id"`
	TrackID     string `json:"track_id"`
	OffsetMS    int64  `json:"offset_ms"`
	Label       string `json:"label,omitempty"`
	Note        string `json:"note,omitempty"`
	CreatedAtMS int64  `json:"created_at_ms"`
}

// writeBookmarks writes the bookmarks as JSON, readable only by the
// server's user because it holds names and notes.
// It creates path exclusively, and removes it again only if writing fails.
func writeBookmarks(path string, marks []exportedBookmark) (retErr error) {
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600) //nolint:gosec // our own work directory
	if err != nil {
		return err
	}
	defer func() {
		retErr = errors.Join(retErr, f.Close())
		if retErr != nil {
			retErr = errors.Join(retErr, removeStaged(path))
		}
	}()
	enc := json.NewEncoder(f)
	enc.SetIndent("", "  ")
	if err := enc.Encode(map[string]any{"format": "enzign-local-audio-bookmarks/1", "bookmarks": marks}); err != nil {
		return err
	}
	return f.Sync()
}

// The JSON export always retains the original text.
func bookmarkText(text string, limit int) string {
	if utf8.RuneCountInString(text) > limit {
		return string([]rune(text)[:limit])
	}
	return text
}
