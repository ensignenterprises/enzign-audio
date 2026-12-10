package httpx

import (
	"log/slog"
	"net/http"
)

func recoverRequest(log *slog.Logger, w *responseRecorder, r *http.Request, requestID string) {
	failure := recover()
	if failure == nil {
		return
	}
	if failure == http.ErrAbortHandler { //nolint:errorlint // Match net/http's exact abort sentinel.
		w.aborted = true
		panic(http.ErrAbortHandler)
	}
	log.ErrorContext(r.Context(), "request handler panicked", "request_id", requestID)
	if w.status != 0 {
		// An already committed response cannot be replaced. Abort it without
		// letting net/http log the panic value or stack.
		w.aborted = true
		panic(http.ErrAbortHandler)
	}
	clear(w.Header())
	w.Header().Set(RequestIDHeader, requestID)
	InternalError(w, r, nil)
}
