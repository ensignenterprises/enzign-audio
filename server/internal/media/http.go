package media

import (
	"context"
	"errors"
	"net/http"
	"net/url"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// TrackURL returns a server-relative playback URL for an opaque track ID.
func TrackURL(base, id string) string { return base + "/media/tracks/" + url.PathEscape(id) }

// StreamingHandlers serves the media operations from the v1 contract.
type StreamingHandlers struct{ service *Service }

// NewHandlers builds the media HTTP handlers.
func NewHandlers(service *Service) *StreamingHandlers { return &StreamingHandlers{service: service} }

type playbackRequestKey struct{}

// PlaybackRequest preserves raw HTTP fields for streaming handlers behind the
// generated strict router. Some conditional requests use multiple field lines.
func PlaybackRequest(next apigen.StrictHandlerFunc, operation string) apigen.StrictHandlerFunc {
	if operation != "GetTrackMedia" && operation != "HeadTrackMedia" {
		return next
	}
	return func(ctx context.Context, w http.ResponseWriter, r *http.Request, request any) (any, error) {
		return next(context.WithValue(ctx, playbackRequestKey{}, r), w, r, request)
	}
}

// PrewarmTrack accepts a best-effort hint from a paired player.
func (h *StreamingHandlers) PrewarmTrack(_ context.Context, req apigen.PrewarmTrackRequestObject) (apigen.PrewarmTrackResponseObject, error) {
	if req.Params.Quality != nil && *req.Params.Quality == highQuality {
		h.service.prepareHigh(req.TrackId)
	} else {
		h.service.prewarm(req.TrackId)
	}
	return apigen.PrewarmTrack202Response{}, nil
}

// GetTrackMedia streams the selected representation.
func (h *StreamingHandlers) GetTrackMedia(ctx context.Context, req apigen.GetTrackMediaRequestObject) (apigen.GetTrackMediaResponseObject, error) {
	return h.response(ctx, req.TrackId, choice{req.Params.Formats, req.Params.Voice, req.Params.Quality})
}

// HeadTrackMedia reports the selected representation's headers.
func (h *StreamingHandlers) HeadTrackMedia(ctx context.Context, req apigen.HeadTrackMediaRequestObject) (apigen.HeadTrackMediaResponseObject, error) {
	return h.response(ctx, req.TrackId, choice{req.Params.Formats, req.Params.Voice, req.Params.Quality})
}

// choice is what a player asks for besides the track.
type choice struct{ formats, voice, quality *string }

func (h *StreamingHandlers) response(ctx context.Context, id string, want choice) (mediaResponse, error) {
	r, ok := ctx.Value(playbackRequestKey{}).(*http.Request)
	if !ok {
		return nil, errors.New("media router did not provide the HTTP request")
	}
	return func(w http.ResponseWriter) { h.serve(w, r.WithContext(ctx), id, want) }, nil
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

func (h *StreamingHandlers) serve(w http.ResponseWriter, r *http.Request, id string, want choice) {
	w.Header().Set("Cache-Control", "private, no-store")
	// An unread body could stall an HTTP/1 response before the first audio write.
	if r.ContentLength != 0 || len(r.TransferEncoding) != 0 {
		if r.ProtoMajor == 1 {
			w.Header().Set("Connection", "close")
		}
		writeProblem(w, r.Method, httpx.NewProblem(http.StatusBadRequest, "", "Playback does not accept a request body"))
		return
	}
	source, err := h.service.tracks.OpenTrack(r.Context(), id)
	if err != nil {
		writeMediaError(w, r, err)
		return
	}
	defer func() { _ = source.File.Close() }()
	if !source.File.Unchanged() {
		writeMediaError(w, r, ErrChanged)
		return
	}

	if want.voice != nil && *want.voice == cleanVoice && h.service.CleansVoices() {
		if err := h.service.serveVoice(w, r, id, source); err != nil {
			writeMediaError(w, r, err)
		}
		return
	}
	if playing, ok := h.service.playingCopy(r, id, source); ok {
		defer func() { _ = playing.File.Close() }()
		if err := h.service.serveOriginal(w, r, id, transcodeType, playing); err != nil {
			writeMediaError(w, r, err)
		}
		return
	}
	// Someone who comes home in the middle of a song hears the rest of the same copy.
	if (want.quality != nil && *want.quality == highQuality) || continuesHigh(r) {
		if sent, err := h.service.serveHigh(w, r, id, source); err != nil {
			writeMediaError(w, r, err)
			return
		} else if sent {
			return
		}
	}
	formats := want.formats
	if h.service.direct() {
		formats, source.Brand = nil, directBrand(source.Brand)
	}
	contentType, transcode, err := representation(source, formats)
	if err != nil {
		writeMediaError(w, r, err)
		return
	}
	if transcode {
		// A finished copy seeks better than a live conversion.
		if sent, err := h.service.serveHigh(w, r, id, source); err != nil {
			writeMediaError(w, r, err)
			return
		} else if sent {
			return
		}
		key := keyFor(id, source)
		if cached, ok := h.service.cache.lookup(key, source); ok {
			defer func() { _ = cached.File.Close() }()
			if err := h.service.serveOriginal(w, r, id, contentType, cached); err != nil {
				writeMediaError(w, r, err)
			}
			return
		}
		if err := h.service.transcode(w, r, source, key); err != nil {
			writeMediaError(w, r, err)
		}
		return
	}
	if err := h.service.serveOriginal(w, r, id, contentType, source); err != nil {
		writeMediaError(w, r, err)
	}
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
	case errors.Is(err, errNotAcceptable), errors.Is(err, errNeedsHTTP11):
		status = http.StatusNotAcceptable
	case errors.Is(err, errBusy):
		status = http.StatusServiceUnavailable
		w.Header().Set("Retry-After", "1")
	case errors.Is(err, errFFmpegMissing), errors.Is(err, errVoice):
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
