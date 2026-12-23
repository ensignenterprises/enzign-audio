package library

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/library/placement"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

const errMoveAdmin serviceError = "Moving something between music and stories requires an admin"

// placedFile is an indexed file with the album or book it is in now.
type placedFile struct {
	id              string
	root            root
	file            indexedFile
	albumID, bookID string
}

func (f placedFile) kind() config.LibraryKind {
	if f.bookID != "" {
		return config.Spoken
	}
	return config.Music
}

func (f placedFile) group() string { return f.albumID + f.bookID }

// placement is empty when the file goes back to its folder's own shelf.
func (f placedFile) placement(kind config.LibraryKind, story string) placement.Placement {
	switch kind {
	case f.root.Kind:
		return placement.Placement{}
	case config.Spoken:
		return placement.Placement{Kind: kind, Story: story}
	default:
		return placement.Placement{Kind: kind}
	}
}

// shelf returns the kind and group of a file, given where it was moved to.
func (f indexedFile) shelf(r root, moved placement.Placement) (config.LibraryKind, collection) {
	if moved.Kind == "" || moved.Kind == r.Kind {
		return r.Kind, f.collection(r)
	}
	r.Kind = moved.Kind
	group := f.collection(r)
	switch {
	case r.Kind != config.Spoken:
	case moved.Story == "":
		// Recordings that share a folder with songs are seldom parts of one
		// story, so a file that was moved by itself is a story by itself.
		group.key, group.title = "file:"+f.path, f.title()
	default:
		group.key = moved.Story
	}
	return r.Kind, group
}

// MoveLibraryItem moves a track, album or book between music and stories.
func (h *HTTPHandlers) MoveLibraryItem(ctx context.Context, req apigen.MoveLibraryItemRequestObject) (apigen.MoveLibraryItemResponseObject, error) {
	if !adminRequest(ctx) {
		return apigen.MoveLibraryItem403ApplicationProblemPlusJSONResponse(problem(http.StatusForbidden, errMoveAdmin)), nil
	}
	if !req.Kind.Valid() || req.Body == nil || !req.Body.Kind.Valid() {
		return apigen.MoveLibraryItem400ApplicationProblemPlusJSONResponse{
			LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, errInvalidKind),
		}, nil
	}
	group, err := h.svc.store.move(ctx, req.Kind, req.ItemId, config.LibraryKind(req.Body.Kind))
	if errors.Is(err, errNotFound) {
		return apigen.MoveLibraryItem404ApplicationProblemPlusJSONResponse(problem(http.StatusNotFound, errNotFound)), nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.MoveLibraryItem200JSONResponse{Kind: req.Body.Kind, ItemId: group}, nil
}
