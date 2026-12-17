// Package favorites keeps each profile's favorite tracks, albums and books.
package favorites

import (
	"context"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Kind is what a favorite points at.
type Kind string

const (
	// Track is a single audio file.
	Track Kind = "track"
	// Album is a music album.
	Album Kind = "album"
	// Book is a spoken-audio book.
	Book Kind = "book"
)

// Favorite is one item a profile marked.
type Favorite struct {
	Kind      Kind
	ItemID    string
	CreatedAt time.Time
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

// Error is a favorites error that callers can handle by kind.
type Error string

func (e Error) Error() string { return string(e) }

const (
	// ErrNoProfile means the caller acts for no profile.
	ErrNoProfile Error = "favorites belong to a profile; use a paired device"
	// ErrNotInLibrary means the item to add is not in the library.
	ErrNotInLibrary Error = "that item is not in the library"
	// ErrInvalidKind means the kind is not track, album or book.
	ErrInvalidKind Error = "favorites are tracks, albums or books"
)

// Service manages favorites.
type Service struct {
	store   store
	catalog Catalog
}

// New returns a favorites service.
func New(database *db.DB, catalog Catalog) *Service {
	return &Service{store: store{db: database}, catalog: catalog}
}

// List returns a profile's favorites, newest first, with the library items
// that are present.
func (s *Service) List(ctx context.Context, profileID string) ([]Favorite, Items, error) {
	list, err := s.store.list(ctx, profileID)
	if err != nil {
		return nil, Items{}, err
	}
	ids := map[Kind][]string{}
	for _, f := range list {
		ids[f.Kind] = append(ids[f.Kind], f.ItemID)
	}
	items, err := s.catalog.Items(ctx, ids[Album], ids[Book], ids[Track])
	return list, items, err
}

// Add marks an item in the library as a favorite. Adding twice keeps the
// first time.
func (s *Service) Add(ctx context.Context, profileID string, kind Kind, itemID string) error {
	if !kind.valid() {
		return ErrInvalidKind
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
	}
	if err != nil {
		return err
	}
	if !items.has(kind, itemID) {
		return ErrNotInLibrary
	}
	if kind == Book {
		itemID = items.Books[itemID].Id
	}
	return s.store.add(ctx, profileID, kind, itemID, time.Now())
}

// Remove unmarks an item. Removing a missing favorite, or one of a kind
// that cannot be a favorite, succeeds: afterwards it is not a favorite.
func (s *Service) Remove(ctx context.Context, profileID string, kind Kind, itemID string) error {
	if !kind.valid() {
		return nil
	}
	if kind == Book {
		canonical, err := s.store.db.CanonicalBookID(ctx, itemID)
		if err != nil {
			return err
		}
		itemID = canonical
	}
	return s.store.remove(ctx, profileID, kind, itemID)
}

func (k Kind) valid() bool { return k == Track || k == Album || k == Book }

func (i Items) has(kind Kind, id string) bool {
	var ok bool
	switch kind {
	case Track:
		_, ok = i.Tracks[id]
	case Album:
		_, ok = i.Albums[id]
	case Book:
		_, ok = i.Books[id]
	}
	return ok
}
