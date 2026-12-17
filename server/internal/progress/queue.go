package progress

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const (
	errInvalidQueue Error = "invalid track list, queue index, playback settings or position"
	errNoQueue      Error = "no queue has been saved for this profile"
)

func (s *Service) saveQueue(ctx context.Context, profile string, q apigen.QueueSnapshot) error {
	if len(q.TrackIds) > 500 || q.Index < 0 || q.Index >= len(q.TrackIds) ||
		q.PositionMs < 0 || q.PositionMs > 1<<53 || !q.RepeatMode.Valid() || q.PlaybackRate < 0.25 || q.PlaybackRate > 4 ||
		q.BookId != nil && (*q.BookId == "" || len(*q.BookId) > 128) {
		return errInvalidQueue
	}
	for _, id := range q.TrackIds {
		if id == "" || len(id) > 128 {
			return errInvalidQueue
		}
	}
	resolved, err := s.resolveQueue(ctx, q)
	if err != nil {
		return err
	}
	return s.store.saveQueue(ctx, profile, resolved.Snapshot)
}

// Resolve all entries before the receiving player replaces its current queue.
// Preserve duplicate tracks and refuse an incomplete queue after a rescan.
func (s *Service) resolveQueue(ctx context.Context, q apigen.QueueSnapshot) (apigen.PlaybackQueue, error) {
	if q.BookId != nil {
		canonical, err := s.store.db.CanonicalBookID(ctx, *q.BookId)
		if err != nil {
			return apigen.PlaybackQueue{}, err
		}
		q.BookId = &canonical
	}
	items, err := s.catalog.Items(ctx, nil, nil, q.TrackIds)
	if err != nil {
		return apigen.PlaybackQueue{}, err
	}
	out := apigen.PlaybackQueue{Snapshot: q, Tracks: make([]apigen.LibraryTrack, len(q.TrackIds))}
	for i, id := range q.TrackIds {
		track, ok := items.Tracks[id]
		if !ok || q.BookId != nil && (track.BookId == nil || *track.BookId != *q.BookId) {
			return apigen.PlaybackQueue{}, ErrNotInLibrary
		}
		out.Tracks[i] = track
	}
	return out, nil
}

func (s *Service) queue(ctx context.Context, profile string) (apigen.PlaybackQueue, error) {
	q, err := s.store.queue(ctx, profile)
	if err != nil {
		return apigen.PlaybackQueue{}, err
	}
	return s.resolveQueue(ctx, q)
}
