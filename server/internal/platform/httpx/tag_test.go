package httpx

import (
	"compress/gzip"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestTagJSON(t *testing.T) {
	body, status, kind := `{"items":["`+strings.Repeat("synthetic ", 300)+`"]}`, http.StatusOK, "application/json"
	handler := CompressJSON(TagJSON(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", kind)
		w.WriteHeader(status)
		_, _ = io.WriteString(w, body[:10])
		_, _ = io.WriteString(w, body[10:])
	}), func(r *http.Request) bool { return r.URL.Path == "/kept" }))
	get := func(path, tag string, headers ...string) *httptest.ResponseRecorder {
		t.Helper()
		w := httptest.NewRecorder()
		// The home listener starts every answer like this.
		w.Header().Set("Cache-Control", "private, no-store")
		r := httptest.NewRequestWithContext(t.Context(), http.MethodGet, path, nil)
		if tag != "" {
			r.Header.Set("If-None-Match", tag)
		}
		for _, name := range headers {
			r.Header.Set(name, "gzip")
		}
		handler.ServeHTTP(w, r)
		return w
	}

	first := get("/kept", "")
	tag := first.Header().Get("ETag")
	if first.Code != 200 || first.Body.String() != body || !strings.HasPrefix(tag, `W/"`) || first.Header().Get("Cache-Control") != "private, no-cache" {
		t.Fatalf("status %d, headers %v", first.Code, first.Header())
	}
	same := get("/kept", tag, "Accept-Encoding")
	if same.Code != http.StatusNotModified || same.Body.Len() != 0 || same.Header().Get("ETag") != tag || same.Header().Get("Content-Encoding") != "" {
		t.Fatalf("status %d, %d bytes, headers %v", same.Code, same.Body.Len(), same.Header())
	}
	zipped := get("/kept", "", "Accept-Encoding")
	reader, err := gzip.NewReader(zipped.Body)
	if err != nil || zipped.Header().Get("ETag") != tag {
		t.Fatalf("compressed: %v, headers %v", err, zipped.Header())
	}
	if data, err := io.ReadAll(reader); err != nil || string(data) != body {
		t.Fatalf("read %d bytes: %v", len(data), err)
	}
	if other := get("/private", tag); other.Code != 200 || other.Header().Get("ETag") != "" || other.Header().Get("Cache-Control") != "private, no-store" {
		t.Fatalf("status %d, headers %v", other.Code, other.Header())
	}

	body = strings.Replace(body, "synthetic", "changed", 1)
	if changed := get("/kept", tag); changed.Code != 200 || changed.Body.String() != body || changed.Header().Get("ETag") == tag {
		t.Fatalf("status %d, headers %v", changed.Code, changed.Header())
	}
	status, kind = http.StatusNotFound, "application/problem+json"
	if missing := get("/kept", tag); missing.Code != 404 || missing.Body.String() != body || missing.Header().Get("ETag") != "" {
		t.Fatalf("status %d, headers %v", missing.Code, missing.Header())
	}
}
