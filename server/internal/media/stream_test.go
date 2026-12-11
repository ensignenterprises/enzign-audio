package media

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"testing"
	"time"
)

// The writer stalls until a canceled request advances the write deadline.
type blockedStreamWriter struct {
	http.ResponseWriter
	writing, interrupted chan struct{}
}

func (w blockedStreamWriter) Write([]byte) (int, error) {
	close(w.writing)
	<-w.interrupted
	return 0, os.ErrDeadlineExceeded
}

func (w blockedStreamWriter) SetWriteDeadline(deadline time.Time) error {
	if !time.Now().Before(deadline) {
		close(w.interrupted)
	}
	return nil
}

func TestCancelUnblocksStreamWrite(t *testing.T) {
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	w := blockedStreamWriter{
		ResponseWriter: httptest.NewRecorder(),
		writing:        make(chan struct{}),
		interrupted:    make(chan struct{}),
	}
	stream := newStreamWriter(w, time.Minute)
	finished := make(chan error, 1)
	go func() {
		_, err := stream.writeContext(ctx, []byte("audio"))
		finished <- err
	}()
	select {
	case <-w.writing:
	case <-time.After(time.Second):
		t.Fatal("write did not start")
	}
	cancel()
	select {
	case err := <-finished:
		if !errors.Is(err, os.ErrDeadlineExceeded) {
			t.Fatalf("interrupted write returned %v", err)
		}
	case <-time.After(time.Second):
		t.Fatal("cancel left the stream blocked")
	}
}
