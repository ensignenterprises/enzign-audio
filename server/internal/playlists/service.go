// Package playlists keeps each profile's ordered track lists.
package playlists

import (
	"context"
	"slices"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// MaxItems bounds a playlist so every edit can rewrite its order at once.
const MaxItems = 5000

// Playlist is a profile's named track list.
type Playlist struct {
	ID        string
	Name      string
	ItemCount int
	CreatedAt time.Time
	UpdatedAt time.Time
}

// Item is one entry. The same track may appear in several items.
type Item struct {
	ID      string
	TrackID string
	AddedAt time.Time
}

// Detail is a playlist, its items in order and the library's tracks for
// the items whose track is present.
type Detail struct {
	Playlist Playlist
	Items    []Item
	Tracks   map[string]apigen.LibraryTrack
}

// Catalog looks tracks up in the library. Absent IDs are not in it.
type Catalog interface {
	Tracks(ctx context.Context, ids []string) (map[string]apigen.LibraryTrack, error)
}

// Error is a playlist error that callers can handle by kind.
type Error string

func (e Error) Error() string { return string(e) }

const (
	// ErrNoProfile means the caller acts for no profile.
	ErrNoProfile Error = "playlists belong to a profile; use a paired device"
	// ErrInvalidName means the name cannot be stored.
	ErrInvalidName Error = "playlist name must be valid text with 1 to 100 characters"
	// ErrNotFound means the profile has no such playlist.
	ErrNotFound Error = "playlist not found"
	// ErrItemNotFound means the playlist has no such item.
	ErrItemNotFound Error = "playlist item not found"
	// ErrTrackNotFound means a track to add is not in the library.
	ErrTrackNotFound Error = "a track is not in the library"
	// ErrTooMany means the playlist would exceed MaxItems.
	ErrTooMany Error = "a playlist holds at most 5000 items"
	// ErrOrderMismatch means a new order does not list each item exactly once.
	ErrOrderMismatch Error = "the new order must list every item of the playlist exactly once"
)

// Service manages playlists.
type Service struct {
	store   store
	catalog Catalog
}

// New returns a playlist service.
func New(database *db.DB, catalog Catalog) *Service {
	return &Service{store: store{db: database}, catalog: catalog}
}

// List returns the profile's playlists by name.
func (s *Service) List(ctx context.Context, profileID string) ([]Playlist, error) {
	return s.store.list(ctx, profileID)
}

// Get returns one of the profile's playlists with its items.
func (s *Service) Get(ctx context.Context, profileID, id string) (Detail, error) {
	p, items, err := s.store.get(ctx, profileID, id)
	if err != nil {
		return Detail{}, err
	}
	return s.describe(ctx, p, items)
}

// Create adds a playlist with the given tracks, which must be in the library.
func (s *Service) Create(ctx context.Context, profileID, name string, trackIDs []string) (Detail, error) {
	name, ok := normalizeName(name)
	if !ok {
		return Detail{}, ErrInvalidName
	}
	if err := s.checkTracks(ctx, trackIDs); err != nil {
		return Detail{}, err
	}
	id, err := s.store.create(ctx, profileID, name, trackIDs, time.Now())
	if err != nil {
		return Detail{}, err
	}
	return s.Get(ctx, profileID, id)
}

// Rename sets a playlist's name.
func (s *Service) Rename(ctx context.Context, profileID, id, name string) (Playlist, error) {
	name, ok := normalizeName(name)
	if !ok {
		return Playlist{}, ErrInvalidName
	}
	return s.store.rename(ctx, profileID, id, name, time.Now())
}

// Delete removes a playlist and its items.
func (s *Service) Delete(ctx context.Context, profileID, id string) error {
	return s.store.delete(ctx, profileID, id)
}

// Add inserts tracks before the item at position, or appends them when
// position is nil or past the end.
func (s *Service) Add(ctx context.Context, profileID, id string, trackIDs []string, position *int) (Detail, error) {
	if err := s.checkTracks(ctx, trackIDs); err != nil {
		return Detail{}, err
	}
	now := time.Now()
	return s.edit(ctx, profileID, id, func(items []Item) ([]Item, error) {
		if len(items)+len(trackIDs) > MaxItems {
			return nil, ErrTooMany
		}
		at := len(items)
		if position != nil && *position >= 0 && *position < at {
			at = *position
		}
		added := make([]Item, len(trackIDs))
		for i, track := range trackIDs {
			added[i] = Item{ID: newID(), TrackID: track, AddedAt: now}
		}
		return slices.Insert(items, at, added...), nil
	})
}

// Remove deletes one item.
func (s *Service) Remove(ctx context.Context, profileID, id, itemID string) (Detail, error) {
	return s.edit(ctx, profileID, id, func(items []Item) ([]Item, error) {
		i := slices.IndexFunc(items, func(it Item) bool { return it.ID == itemID })
		if i < 0 {
			return nil, ErrItemNotFound
		}
		return slices.Delete(items, i, i+1), nil
	})
}

// Reorder puts the items in the order of itemIDs, which must list each
// current item exactly once.
func (s *Service) Reorder(ctx context.Context, profileID, id string, itemIDs []string) (Detail, error) {
	return s.edit(ctx, profileID, id, func(items []Item) ([]Item, error) {
		if len(itemIDs) != len(items) {
			return nil, ErrOrderMismatch
		}
		byID := make(map[string]Item, len(items))
		for _, it := range items {
			byID[it.ID] = it
		}
		ordered := make([]Item, 0, len(items))
		for _, itemID := range itemIDs {
			it, ok := byID[itemID]
			if !ok {
				return nil, ErrOrderMismatch
			}
			delete(byID, itemID)
			ordered = append(ordered, it)
		}
		return ordered, nil
	})
}

func (s *Service) edit(ctx context.Context, profileID, id string, change func([]Item) ([]Item, error)) (Detail, error) {
	p, items, err := s.store.edit(ctx, profileID, id, change, time.Now())
	if err != nil {
		return Detail{}, err
	}
	return s.describe(ctx, p, items)
}

func (s *Service) describe(ctx context.Context, p Playlist, items []Item) (Detail, error) {
	ids := make([]string, len(items))
	for i, it := range items {
		ids[i] = it.TrackID
	}
	tracks, err := s.catalog.Tracks(ctx, ids)
	return Detail{Playlist: p, Items: items, Tracks: tracks}, err
}

func (s *Service) checkTracks(ctx context.Context, ids []string) error {
	if len(ids) > MaxItems {
		return ErrTooMany
	}
	if len(ids) == 0 {
		return nil
	}
	found, err := s.catalog.Tracks(ctx, ids)
	if err != nil {
		return err
	}
	for _, id := range ids {
		if _, ok := found[id]; !ok {
			return ErrTrackNotFound
		}
	}
	return nil
}

func normalizeName(name string) (string, bool) {
	name = strings.TrimSpace(name)
	if name == "" || !utf8.ValidString(name) || utf8.RuneCountInString(name) > 100 {
		return name, false
	}
	return name, !strings.ContainsFunc(name, unicode.IsControl)
}
