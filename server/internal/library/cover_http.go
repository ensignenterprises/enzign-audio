package library

import (
	"bytes"
	"context"
	"errors"
	"net/http"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

// coverWorkers bounds the covers read and scaled at once.
const coverWorkers = 2

// A changed picture can take a day to appear on a device that has the old one.
const coverCaching = "private, max-age=86400"

// GetLibraryCover serves a re-encoded thumbnail without the original image's metadata.
func (h *HTTPHandlers) GetLibraryCover(ctx context.Context, req apigen.GetLibraryCoverRequestObject) (apigen.GetLibraryCoverResponseObject, error) {
	if req.Params.Size != nil && *req.Params.Size < 1 {
		return apigen.GetLibraryCover400ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusBadRequest, errInvalidCoverSize)}, nil
	}
	known := func(string) bool { return false }
	if tags := req.Params.IfNoneMatch; tags != nil {
		known = func(tag string) bool { return strings.Contains(*tags, `"`+tag+`"`) }
	}
	found, err := h.covers.thumbnail(ctx, req.Kind, req.ItemId, thumbnailEdge(req.Params.Size), known)
	if errors.Is(err, errNotFound) {
		return apigen.GetLibraryCover404ApplicationProblemPlusJSONResponse(problem(http.StatusNotFound, errNotFound)), nil
	}
	if err != nil {
		return nil, err
	}
	tag, caching := `"`+found.tag+`"`, coverCaching
	if found.data == nil {
		return apigen.GetLibraryCover304Response{Headers: apigen.GetLibraryCover304ResponseHeaders{CacheControl: &caching, ETag: &tag}}, nil
	}
	return apigen.GetLibraryCover200ImagejpegResponse{
		Body: bytes.NewReader(found.data), ContentLength: int64(len(found.data)),
		Headers: apigen.GetLibraryCover200ResponseHeaders{CacheControl: &caching, ETag: &tag},
	}, nil
}
