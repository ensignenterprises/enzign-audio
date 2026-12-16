package httpx

import (
	"context"
	"errors"
	"net/http"
	"time"
)

// StreamWriter sets a fresh deadline as the response makes progress.
type StreamWriter struct {
	writer     http.ResponseWriter
	controller *http.ResponseController
	timeout    time.Duration
}

// NewStreamWriter wraps a response with per-write deadlines.
func NewStreamWriter(w http.ResponseWriter, timeout time.Duration) StreamWriter {
	return StreamWriter{writer: w, controller: http.NewResponseController(w), timeout: timeout}
}

// Header returns the underlying response headers.
func (w StreamWriter) Header() http.Header { return w.writer.Header() }

// WriteContext interrupts stalled output on revocation or disconnect.
func (w StreamWriter) WriteContext(ctx context.Context, p []byte, flush bool) (int, error) {
	if err := ctx.Err(); err != nil {
		return 0, err
	}
	err := w.controller.SetWriteDeadline(time.Now().Add(w.timeout))
	if err != nil && !errors.Is(err, http.ErrNotSupported) {
		return 0, err
	}
	// Revocation can happen while a client is stalled in Write or Flush.
	done := make(chan struct{})
	stop := context.AfterFunc(ctx, func() {
		_ = w.controller.SetWriteDeadline(time.Now())
		close(done)
	})
	defer func() {
		if !stop() {
			<-done
		}
	}()
	n, err := w.writer.Write(p)
	if err == nil && flush {
		err = w.controller.Flush()
	}
	if err == nil {
		err = ctx.Err()
	}
	return n, err
}
