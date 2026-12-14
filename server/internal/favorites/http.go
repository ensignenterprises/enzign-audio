package favorites

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// FavoriteHandlers implements the favorites operations of the generated API.
type FavoriteHandlers struct {
	svc      *Service
	mediaURL func(trackID string) string
}

// NewHandlers returns HTTP handlers backed by svc. mediaURL builds a track's
// playback URL.
func NewHandlers(svc *Service, mediaURL func(string) string) *FavoriteHandlers {
	return &FavoriteHandlers{svc: svc, mediaURL: mediaURL}
}

// ListFavorites returns the caller's favorites.
func (h *FavoriteHandlers) ListFavorites(ctx context.Context, _ apigen.ListFavoritesRequestObject) (apigen.ListFavoritesResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.ListFavorites403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: meProblem(ErrNoProfile)}, nil
	}
	list, items, err := h.svc.List(ctx, profileID)
	if err != nil {
		return nil, err
	}
	out := make([]apigen.Favorite, len(list))
	for i, f := range list {
		out[i] = apigen.Favorite{Kind: apigen.FavoriteKind(f.Kind), Id: f.ItemID, CreatedAt: f.CreatedAt}
		if a, ok := items.Albums[f.ItemID]; ok && f.Kind == Album {
			out[i].Album = &a
		}
		if b, ok := items.Books[f.ItemID]; ok && f.Kind == Book {
			out[i].Book = &b
		}
		if t, ok := items.Tracks[f.ItemID]; ok && f.Kind == Track {
			t.MediaUrl = h.mediaURL(t.Id)
			out[i].Track = &t
		}
	}
	return apigen.ListFavorites200JSONResponse{Items: out}, nil
}

// AddFavorite marks a library item as the caller's favorite.
func (h *FavoriteHandlers) AddFavorite(ctx context.Context, req apigen.AddFavoriteRequestObject) (apigen.AddFavoriteResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.AddFavorite403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: meProblem(ErrNoProfile)}, nil
	}
	err := h.svc.Add(ctx, profileID, Kind(req.Kind), req.ItemId)
	if errors.Is(err, ErrNotInLibrary) || errors.Is(err, ErrInvalidKind) {
		return apigen.AddFavorite404ApplicationProblemPlusJSONResponse(problem(http.StatusNotFound, err)), nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.AddFavorite204Response{}, nil
}

// RemoveFavorite unmarks one of the caller's favorites.
func (h *FavoriteHandlers) RemoveFavorite(ctx context.Context, req apigen.RemoveFavoriteRequestObject) (apigen.RemoveFavoriteResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.RemoveFavorite403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: meProblem(ErrNoProfile)}, nil
	}
	if err := h.svc.Remove(ctx, profileID, Kind(req.Kind), req.ItemId); err != nil {
		return nil, err
	}
	return apigen.RemoveFavorite204Response{}, nil
}

func meProblem(err Error) apigen.MeProblemApplicationProblemPlusJSONResponse {
	return apigen.MeProblemApplicationProblemPlusJSONResponse(problem(http.StatusForbidden, err))
}

func problem(status int, err error) apigen.Problem {
	slugs := map[Error]string{ErrNoProfile: "profile-required", ErrNotInLibrary: "not-in-library", ErrInvalidKind: "not-in-library"}
	e, _ := errors.AsType[Error](err)
	p := httpx.NewProblem(status, "https://github.com/ensignenterprises/enzign-audio/problems/"+slugs[e], "")
	detail := string(e)
	p.Detail = &detail
	return p
}
