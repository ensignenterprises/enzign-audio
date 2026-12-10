package media

import (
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
	err := w.controller.SetWriteDeadline(time.Now().Add(w.timeout))
	if err != nil && !errors.Is(err, http.ErrNotSupported) {
		return 0, err
	}
	return w.writer.Write(p)
}
