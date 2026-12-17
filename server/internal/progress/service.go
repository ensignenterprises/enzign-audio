// Package progress keeps each profile's listening positions and recently
// played items.
package progress

import (
	"context"
	"time"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Kind is what a position or recent play refers to.
type Kind string

const (
	// Track is a single audio file.
	Track Kind = "track"
	// Album is a music album; it has recent plays but no position.
	Album Kind = "album"
	// Book is a spoken-audio book; its position is a part and an offset.
	Book Kind = "book"
)

// MaxRecents is how many recently played items a profile keeps.
const MaxRecents = 200

// Progress is where a profile is in a track or book.
type Progress struct {
	Kind       Kind
	ItemID     string
	TrackID    string
	PositionMs int64
	DurationMs *int64
	Rate       float64
	FinishedAt *time.Time
	Hidden     bool
	UpdatedAt  time.Time
}

// Update is a position saved by a device. A zero UpdatedAt means now.
type Update struct {
	TrackID    string
	PositionMs int64
	DurationMs *int64
	Rate       float64
	Finished   bool
	Hidden     bool
	UpdatedAt  time.Time
}

// Recent is the latest time a profile played an item.
type Recent struct {
	Kind     Kind
	ItemID   string
	PlayedAt time.Time
}

// Items holds library summaries by ID; absent IDs are not in the library.
type Items struct {
	Albums map[string]apigen.LibraryAlbum
	Books  map[string]apigen.LibraryBook
	Tracks map[string]apigen.LibraryTrack
}

// Catalog looks items up in the library.
type Catalog interface {
	Items(ctx context.Context, albumIDs, bookIDs, trackIDs []string) (Items, error)
}

// Error is a progress error that callers can handle by kind.
type Error string

func (e Error) Error() string { return string(e) }

const (
	// ErrNoProfile means the caller acts for no profile.
	ErrNoProfile Error = "progress belongs to a profile; use a paired device"
	// ErrNotFound means no position is saved for the item.
	ErrNotFound Error = "no position is saved for that item"
	// ErrNotInLibrary means the item, or the book's part, is not in the library.
	ErrNotInLibrary Error = "that item is not in the library"
	// ErrInvalid means the position cannot be stored.
	ErrInvalid Error = "a position needs a track of the item, a non-negative offset and a rate from 0.25 to 4"
)

// Service manages positions and recent plays.
type Service struct {
	store   store
	catalog Catalog
	now     func() time.Time
}

// New returns a progress service.
func New(database *db.DB, catalog Catalog) *Service {
	return &Service{store: store{db: database}, catalog: catalog, now: time.Now}
}

// Save stores a position unless a newer one is stored, and returns the
// stored state. Times after the server's clock count as now.
func (s *Service) Save(ctx context.Context, profileID string, kind Kind, itemID string, u Update) (Progress, error) {
	if u.Rate == 0 {
		u.Rate = 1
	}
	if kind == Track && u.TrackID == "" {
		u.TrackID = itemID
	}
	switch {
	case kind != Track && kind != Book, u.PositionMs < 0, u.Rate < 0.25, u.Rate > 4,
		u.DurationMs != nil && *u.DurationMs < 0, u.TrackID == "", kind == Track && u.TrackID != itemID:
		return Progress{}, ErrInvalid
	}
	if now := s.now(); u.UpdatedAt.IsZero() || u.UpdatedAt.After(now) {
		u.UpdatedAt = now
	}
	var books []string
	if kind == Book {
		books = []string{itemID}
	}
	items, err := s.catalog.Items(ctx, nil, books, []string{u.TrackID})
	if err != nil {
		return Progress{}, err
	}
	track, ok := items.Tracks[u.TrackID]
	if !ok {
		return Progress{}, ErrNotInLibrary
	}
	if kind == Book {
		book, ok := items.Books[itemID]
		if !ok || track.BookId == nil || *track.BookId != book.Id {
			return Progress{}, ErrNotInLibrary
		}
		itemID = book.Id
	}
	return s.store.save(ctx, profileID, kind, itemID, u)
}

// Get returns the stored position in one item.
func (s *Service) Get(ctx context.Context, profileID string, kind Kind, itemID string) (Progress, error) {
	if kind == Book {
		canonical, err := s.store.db.CanonicalBookID(ctx, itemID)
		if err != nil {
			return Progress{}, err
		}
		itemID = canonical
	}
	return s.store.get(ctx, profileID, kind, itemID)
}

// Delete forgets the position in one item.
func (s *Service) Delete(ctx context.Context, profileID string, kind Kind, itemID string) error {
	if kind == Book {
		canonical, err := s.store.db.CanonicalBookID(ctx, itemID)
		if err != nil {
			return err
		}
		itemID = canonical
	}
	return s.store.delete(ctx, profileID, kind, itemID)
}

// List returns positions, most recently updated first. With unfinished,
// only visible, unfinished positions are listed.
func (s *Service) List(ctx context.Context, profileID string, unfinished bool, limit int) ([]Progress, Items, error) {
	list, err := s.store.list(ctx, profileID, unfinished, limit)
	if err != nil {
		return nil, Items{}, err
	}
	var books, tracks []string
	for _, p := range list {
		if p.Kind == Book {
			books = append(books, p.ItemID)
		}
		tracks = append(tracks, p.TrackID)
	}
	items, err := s.catalog.Items(ctx, nil, books, tracks)
	return list, items, err
}

// MarkPlayed records a play of an item in the library, keeping the latest
// play per item and the newest MaxRecents items. A zero time means now.
func (s *Service) MarkPlayed(ctx context.Context, profileID string, kind Kind, itemID string, at time.Time) error {
	if now := s.now(); at.IsZero() || at.After(now) {
		at = now
	}
	one := []string{itemID}
	var items Items
	var err error
	switch kind {
	case Track:
		items, err = s.catalog.Items(ctx, nil, nil, one)
	case Album:
		items, err = s.catalog.Items(ctx, one, nil, nil)
	case Book:
		items, err = s.catalog.Items(ctx, nil, one, nil)
	default:
		return ErrNotInLibrary
	}
	if err != nil {
		return err
	}
	_, track := items.Tracks[itemID]
	_, album := items.Albums[itemID]
	book, isBook := items.Books[itemID]
	if !track && !album && !isBook {
		return ErrNotInLibrary
	}
	if isBook {
		itemID = book.Id
	}
	return s.store.markPlayed(ctx, profileID, kind, itemID, at)
}

// Recents returns recently played items, newest first, with the library
// items that are present.
func (s *Service) Recents(ctx context.Context, profileID string, limit int) ([]Recent, Items, error) {
	list, err := s.store.recents(ctx, profileID, limit)
	if err != nil {
		return nil, Items{}, err
	}
	ids := map[Kind][]string{}
	for _, r := range list {
		ids[r.Kind] = append(ids[r.Kind], r.ItemID)
	}
	items, err := s.catalog.Items(ctx, ids[Album], ids[Book], ids[Track])
	return list, items, err
}

const errBookmark Error = "Invalid bookmark position, label or note"

func (s *Service) saveBookmark(ctx context.Context, profile, book, id string, p *apigen.SpokenPosition) error {
	if p == nil || id == "" || utf8.RuneCountInString(id) > 128 || p.TrackId == "" ||
		utf8.RuneCountInString(p.TrackId) > 128 || p.PositionMs < 0 ||
		utf8.RuneCountInString(p.Label) > 160 || utf8.RuneCountInString(p.Note) > 4096 {
		return errBookmark
	}
	items, err := s.catalog.Items(ctx, nil, []string{book}, []string{p.TrackId})
	if err != nil {
		return err
	}
	t := items.Tracks[p.TrackId]
	canonical, ok := items.Books[book]
	if !ok || t.BookId == nil || *t.BookId != canonical.Id {
		return ErrNotInLibrary
	}
	if t.DurationMs > 0 && p.PositionMs > t.DurationMs {
		return errBookmark
	}
	return s.store.putBookmark(ctx, profile, canonical.Id, id, *p, s.now())
}
