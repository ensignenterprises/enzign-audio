package httpx

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestLimitRequestBodies(t *testing.T) {
	var readErr error
	h := LimitRequestBodies(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		_, readErr = io.Copy(io.Discard, r.Body)
	}))
	for size, wantErr := range map[int]bool{MaxRequestBody: false, MaxRequestBody + 1: true} {
		req := httptest.NewRequest(http.MethodPost, "/", strings.NewReader(strings.Repeat("x", size)))
		h.ServeHTTP(httptest.NewRecorder(), req)
		if (readErr != nil) != wantErr {
			t.Errorf("%d-byte body: read error %v", size, readErr)
		}
	}
}
