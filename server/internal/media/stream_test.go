package media

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// The writer stalls until a canceled request advances the write deadline.
type blockedStreamWriter struct {
	http.ResponseWriter
	stalled, interrupted chan struct{}
	flush                bool
}

func (w blockedStreamWriter) Write(p []byte) (int, error) {
	if w.flush {
		return w.ResponseWriter.Write(p)
	}
	return 0, w.stall()
}

func (w blockedStreamWriter) FlushError() error {
	return w.stall()
}

func (w blockedStreamWriter) stall() error {
	close(w.stalled)
	<-w.interrupted
	return os.ErrDeadlineExceeded
}

func (w blockedStreamWriter) SetWriteDeadline(deadline time.Time) error {
	if !time.Now().Before(deadline) {
		close(w.interrupted)
	}
	return nil
}

func TestCancelUnblocksTranscodeOutput(t *testing.T) {
	for _, tc := range []struct {
		name  string
		flush bool
	}{{name: "write"}, {name: "flush", flush: true}} {
		t.Run(tc.name, func(t *testing.T) {
			request, revoke := context.WithCancel(t.Context())
			defer revoke()
			ctx, cancel := context.WithCancelCause(request)
			defer cancel(nil)
			w := blockedStreamWriter{
				ResponseWriter: httptest.NewRecorder(),
				stalled:        make(chan struct{}),
				interrupted:    make(chan struct{}),
				flush:          tc.flush,
			}
			output := &transcodeOutput{stream: httpx.NewStreamWriter(w, time.Minute), source: &editingFile{}, ctx: ctx, cancel: cancel}
			finished := make(chan error, 1)
			go func() {
				_, err := output.Write([]byte("audio"))
				finished <- err
			}()
			select {
			case <-w.stalled:
			case <-time.After(time.Second):
				t.Fatal("output did not stall")
			}
			revoke()
			select {
			case err := <-finished:
				if !errors.Is(err, os.ErrDeadlineExceeded) {
					t.Fatalf("interrupted output returned %v", err)
				}
			case <-time.After(time.Second):
				t.Fatal("cancel left the transcode blocked")
			}
		})
	}
}
