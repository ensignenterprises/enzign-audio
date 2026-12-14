package localaudio

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strings"
)

// Target kinds in this server's library.
const (
	TargetTrack = "track"
	TargetAlbum = "album"
	TargetBook  = "book"
)

// Target is a library item a person's data points at. For a position in a
// book, TrackID and OffsetMS say where in the book.
type Target struct {
	Kind     string
	ID       string
	TrackID  string
	OffsetMS int64
}

// Favorite is a planned favorite.
type Favorite struct {
	Target      Target
	CreatedAtMS int64
}

// Playlist is a planned playlist. Items keep their order; unmatched items
// are left out.
type Playlist struct {
	Name                     string
	CreatedAtMS, UpdatedAtMS int64
	Items                    []Target
}

// Progress is a planned listening position.
type Progress struct {
	Target                 Target
	PositionMS, DurationMS int64
	Rate                   float64
	Finished, Hidden       bool
	UpdatedAtMS            int64
	FinishedAtMS           int64
}

// Bookmark is a planned spoken bookmark.
type Bookmark struct {
	Target      Target
	Label, Note string
	CreatedAtMS int64
}

// Recent is a planned recently played item.
type Recent struct {
	Target     Target
	PlayedAtMS int64
}

// Person is everything planned for one account.
type Person struct {
	Account   Account
	Favorites []Favorite
	Playlists []Playlist
	Progress  []Progress
	Bookmarks []Bookmark
	Recents   []Recent
}

// Unmatched is an item that can't be carried over, for the report.
type Unmatched struct {
	Person, What, MediaKind, MediaID, Root, RelPath, Title, Reason string
}

// Plan is the result of planning an import. Nothing is written yet.
type Plan struct {
	Accounts  []Account // every admin and listener in Local Audio
	People    []Person  // the selected accounts
	Unmatched []Unmatched
	Files     map[Method]int // matched Local Audio files by method
	FileCount int
	Roots     []RootSuggestion
}

// Options select what to plan.
type Options struct {
	Mounts []Mount
	// People names the accounts to carry over, case-insensitively. Empty
	// selects every admin and listener.
	People []string
	// Hash returns a file's SHA-256 as hex. Defaults to HashFile.
	Hash func(path string) (string, error)
}

// ErrUnknownPerson reports a name in Options.People with no account.
var ErrUnknownPerson = errors.New("localaudio: no such Local Audio account")

// Build plans an import of src onto the library tracks.
func Build(ctx context.Context, src *Source, tracks []Track, opts Options) (Plan, error) {
	snap, err := src.read(ctx)
	if err != nil {
		return Plan{}, fmt.Errorf("read Local Audio database: %w", err)
	}
	selected, err := selectPeople(snap.Accounts, opts.People)
	if err != nil {
		return Plan{}, err
	}
	if opts.Hash == nil {
		opts.Hash = HashFile
	}
	r := resolver{snap: snap, m: match(snap, tracks, opts.Mounts, opts.Hash), assets: map[string]asset{}, roots: map[string]root{}}
	for _, a := range snap.Assets {
		r.assets[a.ID] = a
	}
	for _, x := range snap.Roots {
		r.roots[x.ID] = x
	}
	plan := Plan{Accounts: snap.Accounts, Files: map[Method]int{}, FileCount: len(snap.Assets), Roots: suggestRoots(snap, opts.Mounts)}
	for _, x := range r.m.byAsset {
		plan.Files[x.method]++
	}
	for _, acct := range selected {
		plan.People = append(plan.People, r.person(acct))
	}
	plan.Unmatched = r.unmatched
	return plan, nil
}

func selectPeople(accounts []Account, names []string) ([]Account, error) {
	if len(names) == 0 {
		return accounts, nil
	}
	var out []Account
	for _, name := range names {
		name = strings.TrimSpace(name)
		// Exact first; then ASCII-only case folding, like Local Audio's
		// NOCASE usernames, so two names that differ beyond ASCII never mix.
		i := slices.IndexFunc(accounts, func(a Account) bool { return a.Name == name })
		if i < 0 {
			i = slices.IndexFunc(accounts, func(a Account) bool { return asciiFold(a.Name) == asciiFold(name) })
		}
		if i < 0 {
			known := make([]string, len(accounts))
			for j, a := range accounts {
				known[j] = a.Name
			}
			return nil, fmt.Errorf("%w: %q (accounts: %s)", ErrUnknownPerson, name, strings.Join(known, ", "))
		}
		if !slices.ContainsFunc(out, func(a Account) bool { return a.ID == accounts[i].ID }) {
			out = append(out, accounts[i])
		}
	}
	return out, nil
}

type resolver struct {
	snap      *snapshot
	m         *matcher
	assets    map[string]asset
	roots     map[string]root
	unmatched []Unmatched
}

func (r *resolver) person(acct Account) Person {
	p := Person{Account: acct}
	for _, f := range r.snap.Favorites {
		if f.UserID == acct.ID {
			if t, ok := r.resolve(acct, "favorite", f.Item); ok {
				p.Favorites = append(p.Favorites, Favorite{Target: t, CreatedAtMS: f.CreatedAtMS})
			}
		}
	}
	for _, pl := range r.snap.Playlists {
		if pl.UserID != acct.ID {
			continue
		}
		out := Playlist{Name: pl.Name, CreatedAtMS: pl.CreatedAtMS, UpdatedAtMS: pl.UpdatedAtMS, Items: []Target{}}
		for _, it := range pl.Items {
			if t, ok := r.resolve(acct, "playlist "+pl.Name, it); ok {
				out.Items = append(out.Items, t)
			}
		}
		p.Playlists = append(p.Playlists, out)
	}
	for _, x := range r.snap.Progress {
		if x.UserID != acct.ID {
			continue
		}
		if t, ok := r.position(acct, "progress", x.Item, x.PositionMS); ok {
			p.Progress = append(p.Progress, Progress{Target: t, PositionMS: x.PositionMS, DurationMS: x.DurationMS,
				Rate: x.Rate, Finished: x.State == "finished", Hidden: x.Hidden, UpdatedAtMS: x.UpdatedAtMS, FinishedAtMS: x.FinishedAtMS})
		}
	}
	for _, b := range r.snap.Bookmarks {
		if b.UserID != acct.ID {
			continue
		}
		if t, ok := r.position(acct, "bookmark", b.Item, b.PositionMS); ok {
			p.Bookmarks = append(p.Bookmarks, Bookmark{Target: t, Label: b.Label, Note: b.Note, CreatedAtMS: b.CreatedAtMS})
		}
	}
	for _, x := range r.snap.Plays {
		if x.UserID == acct.ID {
			if t, ok := r.resolve(acct, "recent", x.Item); ok {
				p.Recents = append(p.Recents, Recent{Target: t, PlayedAtMS: x.PlayedAtMS})
			}
		}
	}
	return p
}

// resolve maps a Local Audio item to a track, album or book.
func (r *resolver) resolve(acct Account, what string, it item) (Target, bool) {
	switch it.Kind {
	case kindRecording:
		for _, a := range r.snap.RecordingAssets[it.ID] {
			if t, _, ok := r.m.track(a); ok {
				return Target{Kind: TargetTrack, ID: t.ID}, true
			}
		}
	case kindRelease:
		var albums []string
		for _, rec := range r.snap.ReleaseRecordings[it.ID] {
			for _, a := range r.snap.RecordingAssets[rec] {
				if t, _, ok := r.m.track(a); ok && t.AlbumID != "" {
					albums = append(albums, t.AlbumID)
					break
				}
			}
		}
		if id := mostCommon(albums); id != "" {
			return Target{Kind: TargetAlbum, ID: id}, true
		}
	case kindEdition:
		if id := r.book(it.ID); id != "" {
			return Target{Kind: TargetBook, ID: id}, true
		}
	default:
		r.miss(acct, what, it, "", "kind not carried over")
		return Target{}, false
	}
	r.miss(acct, what, it, r.firstAsset(it), "no matching file")
	return Target{}, false
}

// position maps a position: a book position becomes a track and offset.
// This server keeps positions in tracks and books only, so a position in a
// whole album is reported instead.
func (r *resolver) position(acct Account, what string, it item, positionMS int64) (Target, bool) {
	switch it.Kind {
	case kindRelease:
		r.miss(acct, what, it, r.firstAsset(it), "a position in a whole album is not carried over")
		return Target{}, false
	case kindEdition:
	default:
		t, ok := r.resolve(acct, what, it)
		if ok && t.Kind == TargetTrack {
			t.TrackID, t.OffsetMS = t.ID, max(0, positionMS)
		}
		return t, ok
	}
	t, ok := r.resolve(acct, what, it)
	if !ok {
		return t, false
	}
	parts := r.snap.EditionParts[it.ID]
	for i, p := range parts {
		if positionMS < p.GlobalEndMS || i == len(parts)-1 {
			track, _, found := r.m.track(p.AssetID)
			if !found || track.BookID != t.ID {
				r.miss(acct, what, it, p.AssetID, "the part at this position has no matching file in the same book")
				return Target{}, false
			}
			t.TrackID = track.ID
			t.OffsetMS = max(0, positionMS-p.GlobalStartMS) + p.AssetStartMS
			return t, true
		}
	}
	r.miss(acct, what, it, "", "the book has no parts")
	return Target{}, false
}

func (r *resolver) book(edition string) string {
	var books []string
	for _, p := range r.snap.EditionParts[edition] {
		if t, _, ok := r.m.track(p.AssetID); ok && t.BookID != "" {
			books = append(books, t.BookID)
		}
	}
	return mostCommon(books)
}

func (r *resolver) firstAsset(it item) string {
	switch it.Kind {
	case kindRecording:
		if a := r.snap.RecordingAssets[it.ID]; len(a) > 0 {
			return a[0]
		}
	case kindRelease:
		for _, rec := range r.snap.ReleaseRecordings[it.ID] {
			if a := r.snap.RecordingAssets[rec]; len(a) > 0 {
				return a[0]
			}
		}
	case kindEdition:
		if p := r.snap.EditionParts[it.ID]; len(p) > 0 {
			return p[0].AssetID
		}
	}
	return ""
}

func (r *resolver) miss(acct Account, what string, it item, assetID, reason string) {
	u := Unmatched{Person: acct.Name, What: what, MediaKind: it.Kind, MediaID: it.ID, Reason: reason, Title: r.title(it)}
	if a, ok := r.assets[assetID]; ok {
		u.Root, u.RelPath = r.roots[a.RootID].Name, a.RelPath
	}
	r.unmatched = append(r.unmatched, u)
}

func (r *resolver) title(it item) string {
	if it.Kind == kindRecording {
		return r.snap.RecordingTags[it.ID].Title
	}
	return r.snap.Titles[it]
}

func asciiFold(s string) string {
	return strings.Map(func(r rune) rune {
		if 'A' <= r && r <= 'Z' {
			return r + 'a' - 'A'
		}
		return r
	}, s)
}

// mostCommon returns the most frequent value, the earliest on ties.
func mostCommon(values []string) string {
	counts := map[string]int{}
	best := ""
	for _, v := range values {
		counts[v]++
		if counts[v] > counts[best] {
			best = v
		}
	}
	return best
}
