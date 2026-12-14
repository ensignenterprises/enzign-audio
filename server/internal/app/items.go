package app

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/favorites"
	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/progress"
)

// favoriteItems gives favorites read access to library summaries.
type favoriteItems struct{ library *library.Service }

func (a favoriteItems) Items(ctx context.Context, albums, books, tracks []string) (favorites.Items, error) {
	items, err := a.library.Items(ctx, albums, books, tracks)
	return favorites.Items(items), err
}

// playlistTracks gives playlists read access to library tracks.
type playlistTracks struct{ library *library.Service }

func (a playlistTracks) Tracks(ctx context.Context, ids []string) (map[string]apigen.LibraryTrack, error) {
	items, err := a.library.Items(ctx, nil, nil, ids)
	return items.Tracks, err
}

// progressItems gives progress read access to library summaries.
type progressItems struct{ library *library.Service }

func (a progressItems) Items(ctx context.Context, albums, books, tracks []string) (progress.Items, error) {
	items, err := a.library.Items(ctx, albums, books, tracks)
	return progress.Items(items), err
}
