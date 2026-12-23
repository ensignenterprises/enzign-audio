package library

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// adminRequest reports whether the caller may manage library folders: the
// local admin socket or a paired device whose profile is an admin. Members
// and the unauthenticated TCP listener are refused. A revoked device's
// request is already canceled.
func adminRequest(ctx context.Context) bool {
	return ctx.Err() == nil && caller.From(ctx).IsAdmin()
}

// ListLibraryRoots lists managed roots, then app-added roots.
func (h *HTTPHandlers) ListLibraryRoots(ctx context.Context, _ apigen.ListLibraryRootsRequestObject) (apigen.ListLibraryRootsResponseObject, error) {
	if !adminRequest(ctx) {
		return apigen.ListLibraryRoots403ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusForbidden, errAdminOnly),
		}, nil
	}
	roots := h.svc.rootList()
	list := apigen.LibraryRootList{SetupNeeded: len(roots) == 0, Roots: make([]apigen.LibraryRoot, 0, len(roots))}
	for _, r := range roots {
		list.Roots = append(list.Roots, rootResponse(r))
	}
	return apigen.ListLibraryRoots200JSONResponse(list), nil
}

// AddLibraryRoot adds a folder chosen with the folder browser and starts a scan.
func (h *HTTPHandlers) AddLibraryRoot(ctx context.Context, req apigen.AddLibraryRootRequestObject) (apigen.AddLibraryRootResponseObject, error) {
	if !adminRequest(ctx) {
		return apigen.AddLibraryRoot403ApplicationProblemPlusJSONResponse(problem(http.StatusForbidden, errAdminOnly)), nil
	}
	added, err := h.svc.addRoot(ctx, req.Body.Path, config.LibraryKind(req.Body.Kind))
	switch {
	case err == nil:
		return apigen.AddLibraryRoot201JSONResponse(rootResponse(added)), nil
	case errors.Is(err, errRootKind), errors.Is(err, errFolderPath):
		return apigen.AddLibraryRoot400ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err),
		}, nil
	case errors.Is(err, errFolderUnreadable):
		return apigen.AddLibraryRoot403ApplicationProblemPlusJSONResponse(problem(http.StatusForbidden, err)), nil
	case errors.Is(err, errFolderNotFound):
		return apigen.AddLibraryRoot404ApplicationProblemPlusJSONResponse(problem(http.StatusNotFound, err)), nil
	case errors.Is(err, errRootOverlap):
		return apigen.AddLibraryRoot409ApplicationProblemPlusJSONResponse(problem(http.StatusConflict, err)), nil
	default:
		return nil, err
	}
}

// RemoveLibraryRoot removes an app-added folder and its catalog entries.
func (h *HTTPHandlers) RemoveLibraryRoot(ctx context.Context, req apigen.RemoveLibraryRootRequestObject) (apigen.RemoveLibraryRootResponseObject, error) {
	if !adminRequest(ctx) {
		return apigen.RemoveLibraryRoot403ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusForbidden, errAdminOnly),
		}, nil
	}
	err := h.svc.removeRoot(ctx, req.RootId)
	switch {
	case err == nil:
		return apigen.RemoveLibraryRoot204Response{}, nil
	case errors.Is(err, errNotFound):
		return apigen.RemoveLibraryRoot404ApplicationProblemPlusJSONResponse(problem(http.StatusNotFound, err)), nil
	case errors.Is(err, errRootManaged):
		return apigen.RemoveLibraryRoot409ApplicationProblemPlusJSONResponse(problem(http.StatusConflict, err)), nil
	default:
		return nil, err
	}
}

// DeleteLibraryTrack deletes an imported file from the library inside an app.
func (h *HTTPHandlers) DeleteLibraryTrack(ctx context.Context, req apigen.DeleteLibraryTrackRequestObject) (apigen.DeleteLibraryTrackResponseObject, error) {
	if !adminRequest(ctx) {
		return apigen.DeleteLibraryTrack403ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusForbidden, errAdminOnly),
		}, nil
	}
	err := h.svc.deleteTrack(ctx, req.TrackId)
	switch {
	case err == nil:
		return apigen.DeleteLibraryTrack204Response{}, nil
	case errors.Is(err, errNoDeletes):
		return apigen.DeleteLibraryTrack403ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusForbidden, err),
		}, nil
	case errors.Is(err, errNotFound):
		return apigen.DeleteLibraryTrack404ApplicationProblemPlusJSONResponse(problem(http.StatusNotFound, err)), nil
	default:
		return nil, err
	}
}

// BrowseServerFolders lists folder names on the server for the folder picker.
func (h *HTTPHandlers) BrowseServerFolders(ctx context.Context, req apigen.BrowseServerFoldersRequestObject) (apigen.BrowseServerFoldersResponseObject, error) {
	if !adminRequest(ctx) {
		return apigen.BrowseServerFolders403ApplicationProblemPlusJSONResponse(problem(http.StatusForbidden, errAdminOnly)), nil
	}
	path := ""
	if req.Params.Path != nil {
		path = *req.Params.Path
		if path == "" {
			return browseBadRequest(errFolderPath), nil
		}
	}
	list, err := h.svc.browse(path)
	switch {
	case err == nil:
		return apigen.BrowseServerFolders200JSONResponse(list), nil
	case errors.Is(err, errFolderPath):
		return browseBadRequest(err), nil
	case errors.Is(err, errFolderUnreadable):
		return apigen.BrowseServerFolders403ApplicationProblemPlusJSONResponse(problem(http.StatusForbidden, err)), nil
	default:
		return apigen.BrowseServerFolders404ApplicationProblemPlusJSONResponse(problem(http.StatusNotFound, err)), nil
	}
}

func browseBadRequest(err error) apigen.BrowseServerFolders400ApplicationProblemPlusJSONResponse {
	return apigen.BrowseServerFolders400ApplicationProblemPlusJSONResponse{
		LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, err),
	}
}

func rootResponse(r root) apigen.LibraryRoot {
	return apigen.LibraryRoot{
		Id: r.id, Path: r.Path, Kind: apigen.LibraryKind(r.Kind), Managed: r.managed, Available: rootAvailable(r),
	}
}
