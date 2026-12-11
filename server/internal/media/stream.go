package media

import (
	"context"
	"errors"
	"net/http"
	"time"
)

// streamWriter sets a fresh deadline as the response makes progress.
type streamWriter struct {
	writer     http.ResponseWriter
	controller *http.ResponseController
	timeout    time.Duration
}

func newStreamWriter(w http.ResponseWriter, timeout time.Duration) streamWriter {
	return streamWriter{writer: w, controller: http.NewResponseController(w), timeout: timeout}
}

func (w streamWriter) Write(p []byte) (int, error) {
	return w.writeContext(context.Background(), p)
}

func (w streamWriter) writeContext(ctx context.Context, p []byte) (int, error) {
	err := w.controller.SetWriteDeadline(time.Now().Add(w.timeout))
	if err != nil && !errors.Is(err, http.ErrNotSupported) {
		return 0, err
	}
	if ctx.Done() == nil {
		return w.writer.Write(p)
	}
	if err := ctx.Err(); err != nil {
		return 0, err
	}
	// Revocation can happen while a client is stalled in Write.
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
	return w.writer.Write(p)
}
