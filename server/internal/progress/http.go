package progress

import (
	"context"
	"errors"
	"net/http"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// ListeningHandlers implements the progress and recents operations of the
// generated API.
type ListeningHandlers struct {
	svc      *Service
	mediaURL func(trackID string) string
}

// NewHandlers returns HTTP handlers backed by svc. mediaURL builds a track's
// playback URL.
func NewHandlers(svc *Service, mediaURL func(string) string) *ListeningHandlers {
	return &ListeningHandlers{svc: svc, mediaURL: mediaURL}
}

// ListProgress returns the caller's positions.
func (h *ListeningHandlers) ListProgress(ctx context.Context, req apigen.ListProgressRequestObject) (apigen.ListProgressResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.ListProgress403ApplicationProblemPlusJSONResponse(problem(ErrNoProfile)), nil
	}
	limit, ok := bounded(req.Params.Limit, 20, 100)
	state := apigen.ListProgressParamsStateContinue
	if req.Params.State != nil {
		state = *req.Params.State
	}
	var bookIDs []string
	if req.Params.BookIds != nil {
		bookIDs = *req.Params.BookIds
		ok = ok && len(bookIDs) >= 1 && len(bookIDs) <= 100
		for _, id := range bookIDs {
			ok = ok && len(id) >= 1 && len(id) <= 128
		}
	}
	if !ok || (state != apigen.ListProgressParamsStateContinue && state != apigen.ListProgressParamsStateAll) {
		return apigen.ListProgress400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: badRequest()}, nil
	}
	list, items, err := h.svc.List(ctx, profileID, state == apigen.ListProgressParamsStateContinue, limit, bookIDs)
	if err != nil {
		return nil, err
	}
	out := make([]apigen.Progress, len(list))
	for i, p := range list {
		out[i] = h.toAPI(p, items)
	}
	return apigen.ListProgress200JSONResponse{Items: out}, nil
}

// GetProgress returns the caller's position in one item.
func (h *ListeningHandlers) GetProgress(ctx context.Context, req apigen.GetProgressRequestObject) (apigen.GetProgressResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.GetProgress403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	p, err := h.svc.Get(ctx, profileID, Kind(req.Kind), req.ItemId)
	if errors.Is(err, ErrNotFound) {
		return apigen.GetProgress404ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.GetProgress200JSONResponse(h.toAPI(p, Items{})), nil
}

// SaveProgress stores the caller's position in one item.
func (h *ListeningHandlers) SaveProgress(ctx context.Context, req apigen.SaveProgressRequestObject) (apigen.SaveProgressResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.SaveProgress403ApplicationProblemPlusJSONResponse(problem(ErrNoProfile)), nil
	}
	b := req.Body
	u := Update{PositionMs: b.PositionMs, DurationMs: b.DurationMs, Finished: b.Finished != nil && *b.Finished,
		Hidden: b.Hidden != nil && *b.Hidden}
	if b.TrackId != nil {
		u.TrackID = *b.TrackId
	}
	if b.PlaybackRate != nil {
		u.Rate = float64(*b.PlaybackRate)
	}
	if b.UpdatedAt != nil {
		u.UpdatedAt = *b.UpdatedAt
	}
	p, err := h.svc.Save(ctx, profileID, Kind(req.Kind), req.ItemId, u)
	switch {
	case errors.Is(err, ErrInvalid):
		return apigen.SaveProgress400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	case errors.Is(err, ErrNotInLibrary):
		return apigen.SaveProgress404ApplicationProblemPlusJSONResponse(problem(err)), nil
	case err != nil:
		return nil, err
	}
	return apigen.SaveProgress200JSONResponse(h.toAPI(p, Items{})), nil
}

// DeleteProgress forgets the caller's position in one item.
func (h *ListeningHandlers) DeleteProgress(ctx context.Context, req apigen.DeleteProgressRequestObject) (apigen.DeleteProgressResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.DeleteProgress403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	if err := h.svc.Delete(ctx, profileID, Kind(req.Kind), req.ItemId); err != nil {
		return nil, err
	}
	return apigen.DeleteProgress204Response{}, nil
}

// ListRecents returns the caller's recently played items.
func (h *ListeningHandlers) ListRecents(ctx context.Context, req apigen.ListRecentsRequestObject) (apigen.ListRecentsResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.ListRecents403ApplicationProblemPlusJSONResponse(problem(ErrNoProfile)), nil
	}
	limit, ok := bounded(req.Params.Limit, 40, MaxRecents)
	if !ok {
		return apigen.ListRecents400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: badRequest()}, nil
	}
	list, items, err := h.svc.Recents(ctx, profileID, limit)
	if err != nil {
		return nil, err
	}
	out := make([]apigen.Recent, len(list))
	for i, r := range list {
		out[i] = apigen.Recent{Kind: apigen.FavoriteKind(r.Kind), Id: r.ItemID, PlayedAt: r.PlayedAt}
		switch r.Kind {
		case Album:
			if a, ok := items.Albums[r.ItemID]; ok {
				out[i].Album = &a
			}
		case Book:
			if b, ok := items.Books[r.ItemID]; ok {
				out[i].Book = &b
			}
		case Track:
			if t, ok := items.Tracks[r.ItemID]; ok {
				t.MediaUrl = h.mediaURL(t.Id)
				out[i].Track = &t
			}
		}
	}
	return apigen.ListRecents200JSONResponse{Items: out}, nil
}

// MarkPlayed records that the caller played an item.
func (h *ListeningHandlers) MarkPlayed(ctx context.Context, req apigen.MarkPlayedRequestObject) (apigen.MarkPlayedResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.MarkPlayed403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	var at time.Time
	if req.Body != nil && req.Body.PlayedAt != nil {
		at = *req.Body.PlayedAt
	}
	err := h.svc.MarkPlayed(ctx, profileID, Kind(req.Kind), req.ItemId, at)
	if errors.Is(err, ErrNotInLibrary) {
		return apigen.MarkPlayed404ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.MarkPlayed204Response{}, nil
}

func (h *ListeningHandlers) toAPI(p Progress, items Items) apigen.Progress {
	out := apigen.Progress{
		Kind: apigen.ProgressKind(p.Kind), Id: p.ItemID, TrackId: p.TrackID, PositionMs: p.PositionMs,
		DurationMs: p.DurationMs, PlaybackRate: float32(p.Rate), FinishedAt: p.FinishedAt, Hidden: p.Hidden,
		UpdatedAt: p.UpdatedAt,
	}
	if t, ok := items.Tracks[p.TrackID]; ok {
		t.MediaUrl = h.mediaURL(t.Id)
		out.Track = &t
	}
	if b, ok := items.Books[p.ItemID]; ok && p.Kind == Book {
		out.Book = &b
	}
	return out
}

func bounded(value *int, fallback, maximum int) (int, bool) {
	if value == nil {
		return fallback, true
	}
	return *value, *value >= 1 && *value <= maximum
}

var slugs = map[Error]string{
	errBookmark:     "invalid-bookmark",
	errInvalidQueue: "invalid-queue", errNoQueue: "queue-not-found",
	ErrNoProfile: "profile-required", ErrNotFound: "progress-not-found",
	ErrNotInLibrary: "not-in-library", ErrInvalid: "invalid-progress",
}

var statuses = map[Error]int{
	errBookmark:     http.StatusBadRequest,
	errInvalidQueue: http.StatusBadRequest, errNoQueue: http.StatusNotFound,
	ErrNoProfile: http.StatusForbidden, ErrNotFound: http.StatusNotFound,
	ErrNotInLibrary: http.StatusNotFound, ErrInvalid: http.StatusBadRequest,
}

func problem(err error) apigen.Problem {
	e, _ := errors.AsType[Error](err)
	p := httpx.NewProblem(statuses[e], "https://github.com/ensignenterprises/enzign-audio/problems/"+slugs[e], "")
	detail := string(e)
	p.Detail = &detail
	return p
}

func wrap(err error) apigen.MeProblemApplicationProblemPlusJSONResponse {
	return apigen.MeProblemApplicationProblemPlusJSONResponse(problem(err))
}

func badRequest() apigen.MeProblemApplicationProblemPlusJSONResponse {
	p := httpx.NewProblem(http.StatusBadRequest, "", "")
	detail := "limit or state is out of range"
	p.Detail = &detail
	return apigen.MeProblemApplicationProblemPlusJSONResponse(p)
}

// SavePlaybackQueue explicitly hands off a queue to the caller's other devices.
func (h *ListeningHandlers) SavePlaybackQueue(ctx context.Context, req apigen.SavePlaybackQueueRequestObject) (apigen.SavePlaybackQueueResponseObject, error) {
	profile, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.SavePlaybackQueue403ApplicationProblemPlusJSONResponse(problem(ErrNoProfile)), nil
	}
	if req.Body == nil {
		return apigen.SavePlaybackQueue400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(errInvalidQueue)}, nil
	}
	err := h.svc.saveQueue(ctx, profile, *req.Body)
	switch {
	case errors.Is(err, errInvalidQueue):
		return apigen.SavePlaybackQueue400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	case errors.Is(err, ErrNotInLibrary):
		return apigen.SavePlaybackQueue404ApplicationProblemPlusJSONResponse(problem(err)), nil
	case err != nil:
		return nil, err
	}
	return apigen.SavePlaybackQueue204Response{}, nil
}

// GetPlaybackQueue rebuilds the caller's queue with current library metadata.
func (h *ListeningHandlers) GetPlaybackQueue(ctx context.Context, _ apigen.GetPlaybackQueueRequestObject) (apigen.GetPlaybackQueueResponseObject, error) {
	profile, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.GetPlaybackQueue403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	out, err := h.svc.queue(ctx, profile)
	if errors.Is(err, errNoQueue) || errors.Is(err, ErrNotInLibrary) {
		return apigen.GetPlaybackQueue404ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	if err != nil {
		return nil, err
	}
	for i, t := range out.Tracks {
		out.Tracks[i].MediaUrl = h.mediaURL(t.Id)
	}
	return apigen.GetPlaybackQueue200JSONResponse(out), nil
}

// SaveSpokenBookmark stores the label and note at a specific part and offset.
func (h *ListeningHandlers) SaveSpokenBookmark(ctx context.Context, req apigen.SaveSpokenBookmarkRequestObject) (apigen.SaveSpokenBookmarkResponseObject, error) {
	profile, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.SaveSpokenBookmark403ApplicationProblemPlusJSONResponse(problem(ErrNoProfile)), nil
	}
	err := h.svc.saveBookmark(ctx, profile, req.BookId, req.BookmarkId, req.Body)
	switch {
	case errors.Is(err, errBookmark):
		return apigen.SaveSpokenBookmark400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	case errors.Is(err, ErrNotInLibrary):
		return apigen.SaveSpokenBookmark404ApplicationProblemPlusJSONResponse(problem(err)), nil
	case err != nil:
		return nil, err
	}
	return apigen.SaveSpokenBookmark204Response{}, nil
}

// ListSpokenBookmarks includes notes for temporarily unavailable parts.
func (h *ListeningHandlers) ListSpokenBookmarks(ctx context.Context, req apigen.ListSpokenBookmarksRequestObject) (apigen.ListSpokenBookmarksResponseObject, error) {
	profile, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.ListSpokenBookmarks403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	list, err := h.svc.store.bookmarks(ctx, profile, req.BookId)
	if err != nil {
		return nil, err
	}
	return apigen.ListSpokenBookmarks200JSONResponse{Items: list}, nil
}

// DeleteSpokenBookmark only affects the paired profile.
func (h *ListeningHandlers) DeleteSpokenBookmark(ctx context.Context, req apigen.DeleteSpokenBookmarkRequestObject) (apigen.DeleteSpokenBookmarkResponseObject, error) {
	profile, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.DeleteSpokenBookmark403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	if err := h.svc.store.deleteBookmark(ctx, profile, req.BookId, req.BookmarkId); err != nil {
		return nil, err
	}
	return apigen.DeleteSpokenBookmark204Response{}, nil
}
