package library

import (
	"bytes"
	"context"
	"errors"
	"net/http"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// HTTPHandlers implements the library operations of the generated API.
type HTTPHandlers struct {
	covers   *coverService
	svc      *Service
	scanURL  string
	mediaURL func(string) string
}

// NewHandlers builds the library handlers for the generated router's base path.
func NewHandlers(svc *Service, basePath string, mediaURL func(string) string, ffmpeg string) *HTTPHandlers {
	return &HTTPHandlers{covers: &coverService{catalog: svc, ffmpeg: ffmpeg, slots: make(chan struct{}, 1)}, svc: svc, scanURL: basePath + "/library/scans/", mediaURL: mediaURL}
}

// StartLibraryScan starts or joins the current scan.
func (h *HTTPHandlers) StartLibraryScan(ctx context.Context, req apigen.StartLibraryScanRequestObject) (apigen.StartLibraryScanResponseObject, error) {
	// Paired devices need an admin profile. The TCP listener stays open to the
	// local administrator until home-network mode adds credentials.
	// A revoked device's request is canceled before revocation returns.
	revoked := ctx.Err() != nil
	if c := caller.From(ctx); c.Kind == caller.Device && (!c.Admin || revoked) {
		//nolint:nilerr // a canceled device request is answered with the 403 problem
		return apigen.StartLibraryScan403ApplicationProblemPlusJSONResponse(problem(http.StatusForbidden, errAdminRequired)), nil
	}
	scan, err := h.svc.startScan(scanOptions{
		full:                req.Params.Full != nil && *req.Params.Full,
		acceptLargeRemovals: req.Params.AcceptLargeRemovals != nil && *req.Params.AcceptLargeRemovals,
	})
	if err != nil {
		return apigen.StartLibraryScan503ApplicationProblemPlusJSONResponse(problem(http.StatusServiceUnavailable, err)), nil
	}
	return apigen.StartLibraryScan202JSONResponse{
		Body: scan, Headers: apigen.StartLibraryScan202ResponseHeaders{Location: h.scanURL + scan.Id},
	}, nil
}

// GetLibraryScan returns the current counters for a recent scan.
func (h *HTTPHandlers) GetLibraryScan(_ context.Context, req apigen.GetLibraryScanRequestObject) (apigen.GetLibraryScanResponseObject, error) {
	scan, err := h.svc.scanStatus(req.ScanId)
	if err != nil {
		return apigen.GetLibraryScan404ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusNotFound, err),
		}, nil
	}
	return apigen.GetLibraryScan200JSONResponse(scan), nil
}

// ListLibraryAlbums returns one title-ordered page.
func (h *HTTPHandlers) ListLibraryAlbums(ctx context.Context, req apigen.ListLibraryAlbumsRequestObject) (apigen.ListLibraryAlbumsResponseObject, error) {
	p, err := newPage(req.Params.Limit, req.Params.Offset)
	if err != nil {
		return apigen.ListLibraryAlbums400ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err),
		}, nil
	}
	items, err := h.svc.store.browse().Albums(ctx, p.limit, p.offset)
	items, next := pageItems(p, items)
	return apigen.ListLibraryAlbums200JSONResponse{Items: items, NextOffset: next}, err
}

// GetLibraryAlbum returns the album and its ordered tracks.
func (h *HTTPHandlers) GetLibraryAlbum(ctx context.Context, req apigen.GetLibraryAlbumRequestObject) (apigen.GetLibraryAlbumResponseObject, error) {
	album, err := h.svc.store.browse().Album(ctx, req.AlbumId)
	if errors.Is(err, errNotFound) {
		return apigen.GetLibraryAlbum404ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusNotFound, err),
		}, nil
	}
	for i := range album.Tracks {
		album.Tracks[i].MediaUrl = h.mediaURL(album.Tracks[i].Id)
	}
	return apigen.GetLibraryAlbum200JSONResponse(album), err
}

// ListLibraryArtists returns one name-ordered page.
func (h *HTTPHandlers) ListLibraryArtists(ctx context.Context, req apigen.ListLibraryArtistsRequestObject) (apigen.ListLibraryArtistsResponseObject, error) {
	p, err := newPage(req.Params.Limit, req.Params.Offset)
	if err != nil {
		return apigen.ListLibraryArtists400ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err),
		}, nil
	}
	items, err := h.svc.store.browse().Artists(ctx, p.limit, p.offset)
	items, next := pageItems(p, items)
	return apigen.ListLibraryArtists200JSONResponse{Items: items, NextOffset: next}, err
}

// ListLibraryArtistTracks filters the artist's tracks before paging.
func (h *HTTPHandlers) ListLibraryArtistTracks(ctx context.Context, req apigen.ListLibraryArtistTracksRequestObject) (apigen.ListLibraryArtistTracksResponseObject, error) {
	p, err := newPage(req.Params.Limit, req.Params.Offset)
	query := ""
	if err == nil && req.Params.Q != nil && strings.TrimSpace(*req.Params.Q) != "" {
		query, err = searchQuery(*req.Params.Q)
	}
	if err != nil {
		return apigen.ListLibraryArtistTracks400ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err),
		}, nil
	}
	result, err := h.svc.store.browse().ArtistTracks(ctx, req.ArtistId, query, p.limit, p.offset)
	if errors.Is(err, errNotFound) {
		return apigen.ListLibraryArtistTracks404ApplicationProblemPlusJSONResponse(problem(http.StatusNotFound, err)), nil
	}
	result.Items, result.NextOffset = pageItems(p, result.Items)
	for i := range result.Items {
		result.Items[i].MediaUrl = h.mediaURL(result.Items[i].Id)
	}
	return apigen.ListLibraryArtistTracks200JSONResponse(result), err
}

// ListLibraryBooks returns one title-ordered page.
func (h *HTTPHandlers) ListLibraryBooks(ctx context.Context, req apigen.ListLibraryBooksRequestObject) (apigen.ListLibraryBooksResponseObject, error) {
	p, err := newPage(req.Params.Limit, req.Params.Offset)
	if err != nil {
		return apigen.ListLibraryBooks400ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err),
		}, nil
	}
	items, err := h.svc.store.browse().Books(ctx, p.limit, p.offset)
	items, next := pageItems(p, items)
	return apigen.ListLibraryBooks200JSONResponse{Items: items, NextOffset: next}, err
}

// GetLibraryBook returns the book and its ordered parts.
func (h *HTTPHandlers) GetLibraryBook(ctx context.Context, req apigen.GetLibraryBookRequestObject) (apigen.GetLibraryBookResponseObject, error) {
	book, err := h.svc.store.browse().Book(ctx, req.BookId)
	if errors.Is(err, errNotFound) {
		return apigen.GetLibraryBook404ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusNotFound, err),
		}, nil
	}
	for i := range book.Parts {
		book.Parts[i].MediaUrl = h.mediaURL(book.Parts[i].Id)
	}
	return apigen.GetLibraryBook200JSONResponse(book), err
}

// GetLibraryStoryFolder returns the separate stories directly in a spoken folder.
func (h *HTTPHandlers) GetLibraryStoryFolder(ctx context.Context, req apigen.GetLibraryStoryFolderRequestObject) (apigen.GetLibraryStoryFolderResponseObject, error) {
	detail, err := h.svc.store.browse().StoryFolder(ctx, req.RootId, req.Params.Folder)
	if errors.Is(err, errNotFound) {
		return apigen.GetLibraryStoryFolder404ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusNotFound, err),
		}, nil
	}
	for i := range detail.Stories {
		for j := range detail.Stories[i].Parts {
			track := &detail.Stories[i].Parts[j]
			track.MediaUrl = h.mediaURL(track.Id)
		}
	}
	return apigen.GetLibraryStoryFolder200JSONResponse(detail), err
}

// SearchLibrary searches indexed title, artist and collection text.
func (h *HTTPHandlers) SearchLibrary(ctx context.Context, req apigen.SearchLibraryRequestObject) (apigen.SearchLibraryResponseObject, error) {
	p, err := newPage(req.Params.Limit, req.Params.Offset)
	if err != nil {
		return searchBadRequest(err), nil
	}
	query, err := searchQuery(req.Params.Q)
	if err != nil {
		return searchBadRequest(err), nil
	}
	items, err := h.svc.store.browse().Search(ctx, query, p.limit, p.offset)
	items, next := pageItems(p, items)
	for i := range items {
		items[i].MediaUrl = h.mediaURL(items[i].Id)
	}
	return apigen.SearchLibrary200JSONResponse{Items: items, NextOffset: next}, err
}

func searchBadRequest(err error) apigen.SearchLibrary400ApplicationProblemPlusJSONResponse {
	return apigen.SearchLibrary400ApplicationProblemPlusJSONResponse{
		LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err),
	}
}

func problem(status int, err error) apigen.LibraryProblemApplicationProblemPlusJSONResponse {
	p := httpx.NewProblem(status, "", "")
	detail := err.Error()
	p.Detail = &detail
	return apigen.LibraryProblemApplicationProblemPlusJSONResponse(p)
}

// GetLibraryCover serves a re-encoded thumbnail without the original image's metadata.
func (h *HTTPHandlers) GetLibraryCover(ctx context.Context, req apigen.GetLibraryCoverRequestObject) (apigen.GetLibraryCoverResponseObject, error) {
	data, err := h.covers.thumbnail(ctx, req.Kind, req.ItemId)
	if errors.Is(err, errNotFound) {
		return apigen.GetLibraryCover404ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusNotFound, errNotFound)}, nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.GetLibraryCover200ImagejpegResponse{Body: bytes.NewReader(data), ContentLength: int64(len(data))}, nil
}

// ListDuplicateCandidates includes file paths, so it requires the same access as root management.
func (h *HTTPHandlers) ListDuplicateCandidates(ctx context.Context, req apigen.ListDuplicateCandidatesRequestObject) (apigen.ListDuplicateCandidatesResponseObject, error) {
	if !adminRequest(ctx) {
		return apigen.ListDuplicateCandidates403ApplicationProblemPlusJSONResponse(problem(http.StatusForbidden, errAdminOnly)), nil
	}
	p, err := newPage(req.Params.Limit, req.Params.Offset)
	if err != nil {
		return apigen.ListDuplicateCandidates400ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err)}, nil
	}
	report, err := h.svc.duplicateReport(ctx, p)
	if err != nil {
		return nil, err
	}
	return apigen.ListDuplicateCandidates200JSONResponse(report), nil
}

// ListLibraryMusic lists indexed audio and relative folder names.
func (h *HTTPHandlers) ListLibraryMusic(ctx context.Context, req apigen.ListLibraryMusicRequestObject) (apigen.ListLibraryMusicResponseObject, error) {
	p, err := newPage(req.Params.Limit, nil)
	spoken := false
	if req.Params.Kind != nil {
		if !req.Params.Kind.Valid() {
			err = errInvalidKind
		}
		spoken = *req.Params.Kind == apigen.ListLibraryMusicParamsKindSpoken
	}
	if err != nil {
		return apigen.ListLibraryMusic400ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err)}, nil
	}
	var after string
	if req.Params.After != nil {
		after = *req.Params.After
	}
	songs, err := h.svc.store.browse().FolderAudio(ctx, p.limit, after, spoken)
	if err != nil {
		return nil, err
	}
	var next *string
	if len(songs) > p.limit {
		songs = songs[:p.limit]
		next = &songs[p.limit-1].Track.Id
	}
	for i, song := range songs {
		songs[i].Track.MediaUrl = h.mediaURL(song.Track.Id)
	}
	return apigen.ListLibraryMusic200JSONResponse{Items: songs, NextAfter: next}, nil
}
