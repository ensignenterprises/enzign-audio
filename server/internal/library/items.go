package library

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/library/browse"
)

// Items holds summaries of library items, keyed by ID.
type Items = browse.Items

// Items looks up albums, books and tracks by ID for features that keep
// references to them, such as favorites and playlists.
func (s *Service) Items(ctx context.Context, albumIDs, bookIDs, trackIDs []string) (Items, error) {
	return s.store.browse().Items(ctx, albumIDs, bookIDs, trackIDs)
}
