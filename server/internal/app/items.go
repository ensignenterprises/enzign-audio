package app

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/favorites"
	"github.com/ensignenterprises/enzign-audio/server/internal/library"
)

// favoriteItems gives favorites read access to library summaries.
type favoriteItems struct{ library *library.Service }

func (a favoriteItems) Items(ctx context.Context, albums, books, tracks []string) (favorites.Items, error) {
	items, err := a.library.Items(ctx, albums, books, tracks)
	return favorites.Items(items), err
}
