package library

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/library/placement"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

const errMoveAdmin serviceError = "Moving something between music and stories requires an admin"

// id is always the same for a group, so that what listeners saved for a moved
// album or story fits it again if they move it back and forth.
func (c collection) id(r root) string {
	sum := sha256.Sum256([]byte(r.id + "\n" + string(r.Kind) + "\n" + c.key))
	return fmt.Sprintf("%x", sum[:16])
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
		group.key, group.title = moved.Story, f.folderTitle(r)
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
