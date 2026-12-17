package ebooks

import (
	"context"
	"errors"
	"io"
	"net/http"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// ShelfHandlers implements the generated ebook operations.
type ShelfHandlers struct{ service *Service }

// NewHandlers connects a shelf to its HTTP handlers.
func NewHandlers(s *Service) *ShelfHandlers { return &ShelfHandlers{s} }

// ListEbooks lists a page in title order.
func (h *ShelfHandlers) ListEbooks(ctx context.Context, req apigen.ListEbooksRequestObject) (apigen.ListEbooksResponseObject, error) {
	page, err := h.service.list(ctx, req.Params)
	if errors.Is(err, invalid) {
		return apigen.ListEbooks400ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: apigen.LibraryProblemApplicationProblemPlusJSONResponse(httpx.NewProblem(400, "", invalid.Error()))}, nil
	}
	if errors.Is(err, unavailable) {
		return apigen.ListEbooks503ApplicationProblemPlusJSONResponse(httpx.NewProblem(503, "", unavailable.Error())), nil
	}
	return apigen.ListEbooks200JSONResponse(page), err
}

// GetEbookContent streams the selected file without interpreting its contents.
func (h *ShelfHandlers) GetEbookContent(ctx context.Context, req apigen.GetEbookContentRequestObject) (apigen.GetEbookContentResponseObject, error) {
	file, size, err := h.service.open(ctx, req.EbookId)
	if errors.Is(err, missing) {
		return apigen.GetEbookContent404ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: apigen.LibraryProblemApplicationProblemPlusJSONResponse(httpx.NewProblem(404, "", missing.Error()))}, nil
	}
	if errors.Is(err, unavailable) {
		return apigen.GetEbookContent503ApplicationProblemPlusJSONResponse(httpx.NewProblem(503, "", unavailable.Error())), nil
	}
	if err != nil {
		return nil, err
	}
	return content{ctx: ctx, response: apigen.GetEbookContent200ApplicationoctetStreamResponse{Body: file, ContentLength: size}}, nil
}

type content struct {
	ctx      context.Context
	response apigen.GetEbookContent200ApplicationoctetStreamResponse
}

type download struct {
	http.ResponseWriter
	ctx    context.Context
	stream httpx.StreamWriter
	sent   int64
}

func (d *download) Write(p []byte) (int, error) {
	n, err := d.stream.WriteContext(d.ctx, p, false)
	d.sent += int64(n)
	return n, err
}

func (c content) VisitGetEbookContentResponse(w http.ResponseWriter) error {
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Set("Content-Disposition", "attachment")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	d := &download{ResponseWriter: w, ctx: c.ctx, stream: httpx.NewStreamWriter(w, 30*time.Second)}
	if closer, ok := c.response.Body.(io.Closer); ok {
		defer func() { _ = closer.Close() }()
	}
	c.response.Body = io.LimitReader(c.response.Body, c.response.ContentLength)
	if err := c.response.VisitGetEbookContentResponse(d); err != nil || d.sent != c.response.ContentLength {
		// Headers are committed. Appending a problem would corrupt the book.
		panic(http.ErrAbortHandler)
	}
	return nil
}

// UploadEbook publishes an original file only for an administrator.
func (h *ShelfHandlers) UploadEbook(ctx context.Context, req apigen.UploadEbookRequestObject) (apigen.UploadEbookResponseObject, error) {
	if !caller.From(ctx).IsAdmin() {
		return apigen.UploadEbook403ApplicationProblemPlusJSONResponse(httpx.NewProblem(403, "", "Administrator required")), nil
	}
	book, err := h.service.upload(ctx, req.Params.Filename, req.Body)
	switch {
	case errors.Is(err, badBook):
		return apigen.UploadEbook400ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: apigen.LibraryProblemApplicationProblemPlusJSONResponse(httpx.NewProblem(400, "", badBook.Error()))}, nil
	case errors.Is(err, exists):
		return apigen.UploadEbook409ApplicationProblemPlusJSONResponse(httpx.NewProblem(409, "", exists.Error())), nil
	case errors.Is(err, tooLarge):
		return apigen.UploadEbook413ApplicationProblemPlusJSONResponse(httpx.NewProblem(413, "", tooLarge.Error())), nil
	case errors.Is(err, unavailable):
		return apigen.UploadEbook503ApplicationProblemPlusJSONResponse(httpx.NewProblem(503, "", unavailable.Error())), nil
	}
	return apigen.UploadEbook201JSONResponse(book), err
}

// GetEbookReading returns the paired profile's reading state for a shared book.
func (h *ShelfHandlers) GetEbookReading(ctx context.Context, req apigen.GetEbookReadingRequestObject) (apigen.GetEbookReadingResponseObject, error) {
	profile, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.GetEbookReading403ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: apigen.MeProblemApplicationProblemPlusJSONResponse(httpx.NewProblem(403, "", "Paired profile required"))}, nil
	}
	state, err := h.service.load(ctx, profile, req.EbookId)
	if errors.Is(err, missing) || errors.Is(err, unavailable) {
		return apigen.GetEbookReading404ApplicationProblemPlusJSONResponse(httpx.NewProblem(404, "", missing.Error())), nil
	}
	return apigen.GetEbookReading200JSONResponse(state), err
}

// SaveEbookReading rejects stale writes instead of losing newer notes.
func (h *ShelfHandlers) SaveEbookReading(ctx context.Context, req apigen.SaveEbookReadingRequestObject) (apigen.SaveEbookReadingResponseObject, error) {
	profile, ok := caller.From(ctx).Profile()
	if !ok {
		return apigen.SaveEbookReading403ApplicationProblemPlusJSONResponse(httpx.NewProblem(403, "", "Paired profile required")), nil
	}
	state, err := h.service.save(ctx, profile, req.EbookId, *req.Body)
	switch {
	case errors.Is(err, invalidReading):
		return apigen.SaveEbookReading400ApplicationProblemPlusJSONResponse{MeProblemApplicationProblemPlusJSONResponse: apigen.MeProblemApplicationProblemPlusJSONResponse(httpx.NewProblem(400, "", invalidReading.Error()))}, nil
	case errors.Is(err, missing), errors.Is(err, unavailable):
		return apigen.SaveEbookReading404ApplicationProblemPlusJSONResponse(httpx.NewProblem(404, "", missing.Error())), nil
	case errors.Is(err, conflict):
		return apigen.SaveEbookReading409ApplicationProblemPlusJSONResponse(httpx.NewProblem(409, "", conflict.Error())), nil
	}
	return apigen.SaveEbookReading200JSONResponse(state), err
}
