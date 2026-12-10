package media

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// TrackURL returns a server-relative playback URL for an opaque track ID.
func TrackURL(base, id string) string { return base + "/media/tracks/" + url.PathEscape(id) }

// StreamingHandlers serves the media operations from the v1 contract.
type StreamingHandlers struct{ service *Service }

// NewHandlers builds the media HTTP handlers.
func NewHandlers(service *Service) *StreamingHandlers { return &StreamingHandlers{service: service} }

// GetTrackMedia streams the selected representation.
func (h *StreamingHandlers) GetTrackMedia(ctx context.Context, req apigen.GetTrackMediaRequestObject) (apigen.GetTrackMediaResponseObject, error) {
	// TODO(M2 profiles and roles): Require household playback access on GET and HEAD.
	p := req.Params
	r := playbackRequest(ctx, http.MethodGet, p.IfMatch, p.IfNoneMatch, p.IfModifiedSince, p.IfUnmodifiedSince)
	if p.Range != nil && !strings.Contains(*p.Range, ",") {
		r.Header.Set("Range", *p.Range)
		setHeader(r.Header, "If-Range", p.IfRange)
	}
	return mediaResponse(func(w http.ResponseWriter) { h.serve(w, r, req.TrackId, p.Formats) }), nil
}

// HeadTrackMedia reports the selected representation's headers.
func (h *StreamingHandlers) HeadTrackMedia(ctx context.Context, req apigen.HeadTrackMediaRequestObject) (apigen.HeadTrackMediaResponseObject, error) {
	p := req.Params
	r := playbackRequest(ctx, http.MethodHead, p.IfMatch, p.IfNoneMatch, p.IfModifiedSince, p.IfUnmodifiedSince)
	return mediaResponse(func(w http.ResponseWriter) { h.serve(w, r, req.TrackId, p.Formats) }), nil
}

// mediaResponse runs ServeContent or FFmpeg when the generated strict router
// hands over the writer, keeping the checked file's lifetime inside the visit.
type mediaResponse func(http.ResponseWriter)

func (f mediaResponse) VisitGetTrackMediaResponse(w http.ResponseWriter) error {
	f(w)
	return nil
}

func (f mediaResponse) VisitHeadTrackMediaResponse(w http.ResponseWriter) error {
	f(w)
	return nil
}

func playbackRequest(ctx context.Context, method string, match, noneMatch, modified, unmodified *string) *http.Request {
	// ServeContent needs only the method, context and conditional headers.
	r := (&http.Request{Method: method, Header: make(http.Header)}).WithContext(ctx)
	setHeader(r.Header, "If-Match", match)
	setHeader(r.Header, "If-None-Match", noneMatch)
	setHeader(r.Header, "If-Modified-Since", modified)
	setHeader(r.Header, "If-Unmodified-Since", unmodified)
	return r
}

func setHeader(h http.Header, key string, value *string) {
	if value != nil {
		h.Set(key, *value)
	}
}

func (h *StreamingHandlers) serve(w http.ResponseWriter, r *http.Request, id string, formats *string) {
	w.Header().Set("Cache-Control", "private, no-store")
	source, err := h.service.tracks.OpenTrack(r.Context(), id)
	if err != nil {
		writeMediaError(w, r, err)
		return
	}
	defer func() { _ = source.File.Close() }()

	contentType, transcode, err := representation(source, formats)
	if err != nil {
		writeMediaError(w, r, err)
		return
	}
	if transcode {
		if err := h.service.transcode(w, r, source); err != nil {
			writeMediaError(w, r, err)
		}
		return
	}
	serveOriginal(w, r, id, contentType, source)
}

func writeMediaError(w http.ResponseWriter, r *http.Request, err error) {
	if r.Context().Err() != nil {
		panic(http.ErrAbortHandler)
	}
	status := http.StatusInternalServerError
	switch {
	case errors.Is(err, ErrNotFound):
		status = http.StatusNotFound
	case errors.Is(err, ErrChanged):
		status = http.StatusConflict
	case errors.Is(err, errNotAcceptable):
		status = http.StatusNotAcceptable
	case errors.Is(err, errFFmpegMissing), errors.Is(err, errBusy):
		status = http.StatusServiceUnavailable
	}
	problem := httpx.NewProblem(status, "", "")
	if mediaErr, ok := errors.AsType[Error](err); ok {
		detail := mediaErr.Error()
		problem.Detail = &detail
	}
	writeProblem(w, r.Method, problem)
}

func writeProblem(w http.ResponseWriter, method string, problem apigen.Problem) {
	if method == http.MethodHead {
		w.Header().Set("Content-Type", "application/problem+json")
		w.WriteHeader(problem.Status)
		return
	}
	httpx.WriteProblem(w, problem)
}
