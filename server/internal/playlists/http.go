package playlists

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// PlaylistHandlers implements the playlist operations of the generated API.
type PlaylistHandlers struct {
	svc      *Service
	mediaURL func(trackID string) string
}

// NewHandlers returns HTTP handlers backed by svc. mediaURL builds a track's
// playback URL.
func NewHandlers(svc *Service, mediaURL func(string) string) *PlaylistHandlers {
	return &PlaylistHandlers{svc: svc, mediaURL: mediaURL}
}

// ListPlaylists returns the caller's playlists.
func (h *PlaylistHandlers) ListPlaylists(ctx context.Context, _ apigen.ListPlaylistsRequestObject) (apigen.ListPlaylistsResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.ListPlaylists403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	list, err := h.svc.List(ctx, profileID)
	if err != nil {
		return nil, err
	}
	out := make([]apigen.Playlist, len(list))
	for i, p := range list {
		out[i] = toAPI(p)
	}
	return apigen.ListPlaylists200JSONResponse{Items: out}, nil
}

// CreatePlaylist adds a playlist for the caller.
func (h *PlaylistHandlers) CreatePlaylist(ctx context.Context, req apigen.CreatePlaylistRequestObject) (apigen.CreatePlaylistResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.CreatePlaylist403ApplicationProblemPlusJSONResponse(problem(ErrNoProfile)), nil
	}
	var tracks []string
	if req.Body.TrackIds != nil {
		tracks = *req.Body.TrackIds
	}
	d, err := h.svc.Create(ctx, profileID, req.Body.Name, tracks)
	switch status(err) {
	case 0:
		if err != nil {
			return nil, err
		}
		return apigen.CreatePlaylist201JSONResponse(h.detail(d)), nil
	case http.StatusNotFound:
		return apigen.CreatePlaylist404ApplicationProblemPlusJSONResponse(problem(err)), nil
	default:
		return apigen.CreatePlaylist400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	}
}

// GetPlaylist returns one of the caller's playlists with its items.
func (h *PlaylistHandlers) GetPlaylist(ctx context.Context, req apigen.GetPlaylistRequestObject) (apigen.GetPlaylistResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.GetPlaylist403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	d, err := h.svc.Get(ctx, profileID, req.PlaylistId)
	if status(err) == http.StatusNotFound {
		return apigen.GetPlaylist404ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.GetPlaylist200JSONResponse(h.detail(d)), nil
}

// RenamePlaylist renames one of the caller's playlists.
func (h *PlaylistHandlers) RenamePlaylist(ctx context.Context, req apigen.RenamePlaylistRequestObject) (apigen.RenamePlaylistResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.RenamePlaylist403ApplicationProblemPlusJSONResponse(problem(ErrNoProfile)), nil
	}
	p, err := h.svc.Rename(ctx, profileID, req.PlaylistId, req.Body.Name)
	switch status(err) {
	case 0:
		if err != nil {
			return nil, err
		}
		return apigen.RenamePlaylist200JSONResponse(toAPI(p)), nil
	case http.StatusNotFound:
		return apigen.RenamePlaylist404ApplicationProblemPlusJSONResponse(problem(err)), nil
	default:
		return apigen.RenamePlaylist400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	}
}

// DeletePlaylist deletes one of the caller's playlists.
func (h *PlaylistHandlers) DeletePlaylist(ctx context.Context, req apigen.DeletePlaylistRequestObject) (apigen.DeletePlaylistResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.DeletePlaylist403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	err := h.svc.Delete(ctx, profileID, req.PlaylistId)
	if status(err) == http.StatusNotFound {
		return apigen.DeletePlaylist404ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.DeletePlaylist204Response{}, nil
}

// AddPlaylistItems adds tracks to one of the caller's playlists.
func (h *PlaylistHandlers) AddPlaylistItems(ctx context.Context, req apigen.AddPlaylistItemsRequestObject) (apigen.AddPlaylistItemsResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.AddPlaylistItems403ApplicationProblemPlusJSONResponse(problem(ErrNoProfile)), nil
	}
	d, err := h.svc.Add(ctx, profileID, req.PlaylistId, req.Body.TrackIds, req.Body.Position)
	switch status(err) {
	case 0:
		if err != nil {
			return nil, err
		}
		return apigen.AddPlaylistItems200JSONResponse(h.detail(d)), nil
	case http.StatusNotFound:
		return apigen.AddPlaylistItems404ApplicationProblemPlusJSONResponse(problem(err)), nil
	default:
		return apigen.AddPlaylistItems400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	}
}

// ReorderPlaylist puts the items of one of the caller's playlists in order.
func (h *PlaylistHandlers) ReorderPlaylist(ctx context.Context, req apigen.ReorderPlaylistRequestObject) (apigen.ReorderPlaylistResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.ReorderPlaylist403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	d, err := h.svc.Reorder(ctx, profileID, req.PlaylistId, req.Body.ItemIds)
	switch status(err) {
	case 0:
		if err != nil {
			return nil, err
		}
		return apigen.ReorderPlaylist200JSONResponse(h.detail(d)), nil
	case http.StatusNotFound:
		return apigen.ReorderPlaylist404ApplicationProblemPlusJSONResponse(problem(err)), nil
	default:
		return apigen.ReorderPlaylist409ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
}

// RemovePlaylistItem removes one item from one of the caller's playlists.
func (h *PlaylistHandlers) RemovePlaylistItem(ctx context.Context, req apigen.RemovePlaylistItemRequestObject) (apigen.RemovePlaylistItemResponseObject, error) {
	profileID, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.RemovePlaylistItem403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	d, err := h.svc.Remove(ctx, profileID, req.PlaylistId, req.ItemId)
	if status(err) == http.StatusNotFound {
		return apigen.RemovePlaylistItem404ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.RemovePlaylistItem200JSONResponse(h.detail(d)), nil
}

func (h *PlaylistHandlers) detail(d Detail) apigen.PlaylistDetail {
	items := make([]apigen.PlaylistItem, len(d.Items))
	for i, it := range d.Items {
		items[i] = apigen.PlaylistItem{Id: it.ID, TrackId: it.TrackID, AddedAt: it.AddedAt}
		if t, ok := d.Tracks[it.TrackID]; ok {
			t.MediaUrl = h.mediaURL(t.Id)
			items[i].Track = &t
		}
	}
	return apigen.PlaylistDetail{Playlist: toAPI(d.Playlist), Items: items}
}

func toAPI(p Playlist) apigen.Playlist {
	return apigen.Playlist{Id: p.ID, Name: p.Name, ItemCount: p.ItemCount, CreatedAt: p.CreatedAt, UpdatedAt: p.UpdatedAt}
}

// problems maps each service error to its HTTP status and problem type.
var problems = map[Error]struct {
	status int
	slug   string
}{
	ErrNoProfile:     {http.StatusForbidden, "profile-required"},
	ErrInvalidName:   {http.StatusBadRequest, "invalid-playlist-name"},
	ErrTooMany:       {http.StatusBadRequest, "playlist-too-long"},
	ErrNotFound:      {http.StatusNotFound, "playlist-not-found"},
	ErrItemNotFound:  {http.StatusNotFound, "playlist-item-not-found"},
	ErrTrackNotFound: {http.StatusNotFound, "not-in-library"},
	ErrOrderMismatch: {http.StatusConflict, "playlist-order-mismatch"},
}

// status returns the HTTP status for a playlist error, or 0 for other errors.
func status(err error) int {
	if e, ok := errors.AsType[Error](err); ok {
		return problems[e].status
	}
	return 0
}

func problem(err error) apigen.Problem {
	e, _ := errors.AsType[Error](err)
	m := problems[e]
	p := httpx.NewProblem(m.status, "https://github.com/ensignenterprises/enzign-audio/problems/"+m.slug, "")
	detail := string(e)
	p.Detail = &detail
	return p
}

func wrap(err error) apigen.MeProblemApplicationProblemPlusJSONResponse {
	return apigen.MeProblemApplicationProblemPlusJSONResponse(problem(err))
}
