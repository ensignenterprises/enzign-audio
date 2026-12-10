package httpx

import (
	"crypto/rand"
	"log/slog"
	"net/http"
	"time"
)

// RequestIDHeader carries the server-generated identifier for a request.
const RequestIDHeader = "X-Request-ID"

type responseRecorder struct {
	http.ResponseWriter
	status  int
	size    int64
	aborted bool
}

func (r *responseRecorder) WriteHeader(code int) {
	r.ResponseWriter.WriteHeader(code)
	if r.status == 0 && (code >= 200 || code == http.StatusSwitchingProtocols) {
		r.status = code
	}
}

func (r *responseRecorder) Write(body []byte) (int, error) {
	r.recordOK()
	n, err := r.ResponseWriter.Write(body)
	r.size += int64(n)
	return n, err
}

func (r *responseRecorder) FlushError() error {
	err := http.NewResponseController(r.ResponseWriter).Flush()
	if err == nil {
		r.recordOK()
	}
	return err
}

func (r *responseRecorder) recordOK() {
	if r.status == 0 {
		r.status = http.StatusOK
	}
}

func (r *responseRecorder) Unwrap() http.ResponseWriter { return r.ResponseWriter }

// LogRequests assigns request IDs, recovers handler panics, and logs requests.
// The info log uses the matched route pattern. The path is debug-only.
func LogRequests(log *slog.Logger, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		requestID := rand.Text()
		w.Header().Set(RequestIDHeader, requestID)
		rec := &responseRecorder{ResponseWriter: w}
		defer logRequest(log, rec, r, requestID, start)
		defer recoverRequest(log, rec, r, requestID)
		next.ServeHTTP(rec, r)
	})
}

func logRequest(log *slog.Logger, w *responseRecorder, r *http.Request, requestID string, start time.Time) {
	route := r.Pattern
	if route == "" {
		route = "unmatched"
	}
	if !w.aborted {
		w.recordOK() // A handler that wrote nothing sent 200.
	}
	size := w.size
	if r.Method == http.MethodHead {
		size = 0
	}
	log.LogAttrs(r.Context(), slog.LevelInfo, "request",
		slog.String("request_id", requestID),
		slog.String("method", logMethod(r.Method)),
		slog.String("route", route),
		slog.Int("status", w.status), // 0 when the request was aborted before a response
		slog.Bool("aborted", w.aborted),
		slog.Int64("size", size),
		slog.Duration("duration", time.Since(start)))
	if log.Enabled(r.Context(), slog.LevelDebug) {
		log.LogAttrs(r.Context(), slog.LevelDebug, "request path",
			slog.String("request_id", requestID),
			slog.String("path", r.URL.EscapedPath()))
	}
}

// logMethod returns the request method if it's a standard one. Go accepts any
// token as a method, so a client could otherwise put library content into
// the info log through it.
func logMethod(method string) string {
	switch method {
	case http.MethodGet, http.MethodHead, http.MethodPost, http.MethodPut, http.MethodPatch,
		http.MethodDelete, http.MethodConnect, http.MethodOptions, http.MethodTrace:
		return method
	}
	return "other"
}
