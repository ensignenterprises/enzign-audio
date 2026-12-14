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

// Profiles creates or reuses the profile an account becomes, inside the
// import's transaction. An existing admin is never demoted.
type Profiles interface {
	Ensure(ctx context.Context, tx *db.Tx, name string, admin bool, createdAtMS int64) (id string, created bool, err error)
}

// Library is what writing needs from this server's library.
type Library struct {
	AlbumTracks, BookTracks map[string][]string // in play order
	Durations               map[string]int64    // track ID -> ms
}

// WriteOptions configure Write.
type WriteOptions struct {
	// Replace clears the data of the profiles a previous import wrote to,
	// then imports again. Profiles and their paired devices stay.
	Replace          bool
	Profiles         Profiles
	Library          Library
	MaxPlaylistItems int
	MaxRecents       int
	// BookmarksPath receives the spoken bookmarks, which this server can't
	// store yet, as part of the export archive.
	BookmarksPath string
}

// Written is what Write stored for one person.
type Written struct {
	Name, ProfileID string
	Admin, Created  bool
	Favorites       int
	Playlists       int
	PlaylistTracks  int
	Progress        int
	Recents         int
	Bookmarks       int // exported, not stored
	Dropped         int // playlist tracks and recents past this server's limits
}

// Write stores plan in database in one transaction: one profile per person,
// with favorites, playlists (albums and books expanded into their tracks,
// order kept), progress and recents. Bookmarks go to opts.BookmarksPath. It
// refuses to run twice unless opts.Replace is set.
func Write(ctx context.Context, database *db.DB, plan Plan, opts WriteOptions) ([]Written, error) {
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
		if err := s.clear(ctx, prior.Profiles); err != nil {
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
	for _, p := range people {
		id, created, err := opts.Profiles.Ensure(ctx, tx, p.Account.Name, p.Account.Admin, p.Account.CreatedAtMS)
		if err != nil {
			return nil, fmt.Errorf("profile for %s: %w", p.Account.Name, err)
		}
		if other, dup := owner[id]; dup {
			return nil, fmt.Errorf("%w: %s and %s", ErrSameProfile, other, p.Account.Name)
		}
		owner[id] = p.Account.Name
		w, err := writePerson(ctx, s, id, p, opts)
		if err != nil {
			return nil, fmt.Errorf("data for %s: %w", p.Account.Name, err)
		}
		w.Created = created
		for _, b := range p.Bookmarks {
			marks = append(marks, exportedBookmark{Profile: p.Account.Name, ProfileID: id, Kind: b.Target.Kind, ItemID: b.Target.ID,
				TrackID: b.Target.TrackID, OffsetMS: b.Target.OffsetMS, Label: b.Label, Note: b.Note, CreatedAtMS: b.CreatedAtMS})
		}
		out = append(out, w)
	}
	if err := writeBookmarks(opts.BookmarksPath, marks); err != nil {
		return nil, fmt.Errorf("export bookmarks: %w", err)
	}
	ids := make([]string, 0, len(owner))
	for _, w := range out {
		ids = append(ids, w.ProfileID)
	}
	if err := s.setMarker(ctx, importMarker{Profiles: ids}); err != nil {
		return nil, err
	}
	return out, tx.Commit()
}

func writePerson(ctx context.Context, s sink, profileID string, p Person, opts WriteOptions) (Written, error) {
	w := Written{Name: p.Account.Name, ProfileID: profileID, Admin: p.Account.Admin, Bookmarks: len(p.Bookmarks)}

	favorites := map[Target]int64{}
	for _, f := range p.Favorites {
		key := Target{Kind: f.Target.Kind, ID: f.Target.ID}
		if at, ok := favorites[key]; !ok || f.CreatedAtMS < at {
			favorites[key] = f.CreatedAtMS
		}
	}
	for t, at := range favorites {
		if err := s.favorite(ctx, profileID, t.Kind, t.ID, at); err != nil {
			return w, err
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
		if err := s.playlist(ctx, profileID, playlistName(pl.Name), pl.CreatedAtMS, pl.UpdatedAtMS, tracks); err != nil {
			return w, err
		}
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
		if err := s.progress(ctx, profileID, row); err != nil {
			return w, err
		}
	}
	w.Progress = len(positions)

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
	if len(recents) > opts.MaxRecents {
		w.Dropped += len(recents) - opts.MaxRecents
		recents = recents[:opts.MaxRecents]
	}
	for _, r := range recents {
		if err := s.recent(ctx, profileID, r.Target.Kind, r.Target.ID, r.PlayedAtMS); err != nil {
			return w, err
		}
	}
	w.Recents = len(recents)
	return w, s.trimRecents(ctx, profileID, opts.MaxRecents)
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
func writeBookmarks(path string, marks []exportedBookmark) (retErr error) {
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600) //nolint:gosec // our own work directory
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, f.Close()) }()
	enc := json.NewEncoder(f)
	enc.SetIndent("", "  ")
	if err := enc.Encode(map[string]any{"format": "enzign-local-audio-bookmarks/1", "bookmarks": marks}); err != nil {
		return err
	}
	return f.Sync()
}
