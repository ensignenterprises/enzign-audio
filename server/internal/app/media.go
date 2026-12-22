package app

import (
	"context"
	"errors"

	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/media"
)

type libraryTracks struct{ catalog *library.Service }

func (a libraryTracks) OpenTrack(ctx context.Context, id string) (media.Source, error) {
	track, err := a.catalog.OpenTrack(ctx, id)
	switch {
	case errors.Is(err, library.ErrPlaybackNotFound):
		return media.Source{}, media.ErrNotFound
	case errors.Is(err, library.ErrPlaybackChanged):
		return media.Source{}, media.ErrChanged
	case err != nil:
		return media.Source{}, err
	}
	return media.Source{
		File: track.File, Container: track.Container, Codec: track.Codec, Brand: track.Brand,
		AudioStream: track.AudioStream, Duration: track.Duration, Size: track.Size, Stamp: track.Stamp, Modified: track.Modified,
	}, nil
}
