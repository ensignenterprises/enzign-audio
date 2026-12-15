package ebooks

import (
	"context"
	"errors"
	"io"
	"net/http"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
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
