package ebooks

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

type stalledDownload struct {
	http.ResponseWriter
	started, interrupted chan struct{}
}

func (w stalledDownload) Write([]byte) (int, error) {
	close(w.started)
	<-w.interrupted
	return 0, context.Canceled
}
func (w stalledDownload) SetWriteDeadline(deadline time.Time) error {
	if !deadline.After(time.Now()) {
		close(w.interrupted)
	}
	return nil
}

func TestRevocationInterruptsBookDownload(t *testing.T) {
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	w := stalledDownload{httptest.NewRecorder(), make(chan struct{}), make(chan struct{})}
	result := make(chan any, 1)
	go func() {
		defer func() { result <- recover() }()
		_ = testContent(ctx, 4).VisitGetEbookContentResponse(w)
	}()
	select {
	case <-w.started:
	case <-time.After(3 * time.Second):
		t.Fatal("missing write")
	}
	cancel()
	select {
	case v := <-result:
		if v != http.ErrAbortHandler { //nolint:errorlint // net/http recognizes only the exact abort sentinel.
			t.Fatalf("unexpected result %v", v)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("download survived revocation")
	}
}

func TestTruncatedBookAbortsWithoutJSON(t *testing.T) {
	w := httptest.NewRecorder()
	defer func() {
		if recover() != http.ErrAbortHandler || w.Body.String() != "book" { //nolint:errorlint // net/http recognizes only the exact abort sentinel.
			t.Fatal("truncated download must abort")
		}
	}()
	_ = testContent(t.Context(), 8).VisitGetEbookContentResponse(w)
}

func testContent(ctx context.Context, size int64) content {
	return content{ctx: ctx, response: apigen.GetEbookContent200ApplicationoctetStreamResponse{Body: strings.NewReader("book"), ContentLength: size}}
}
