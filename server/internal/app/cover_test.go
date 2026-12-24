package app

import (
	"image"
	"image/jpeg"
	"image/png"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func testLibraryCovers(t *testing.T, app http.Handler, albumID, bookID, trackID, spoken string) {
	t.Helper()
	get := func(key string, status int) image.Config {
		t.Helper()
		w := httptest.NewRecorder()
		app.ServeHTTP(w, httptest.NewRequestWithContext(t.Context(), http.MethodGet, APIBase+"/library/covers/"+key, nil))
		if w.Code != status {
			t.Fatalf("cover %s: status %d, want %d", key, w.Code, status)
		}
		if status != http.StatusOK {
			return image.Config{}
		}
		cfg, err := jpeg.DecodeConfig(w.Body)
		if err != nil || w.Header().Get("Content-Type") != "image/jpeg" || cfg.Width <= 0 || cfg.Height <= 0 {
			t.Fatalf("invalid JPEG cover: %v", err)
		}
		return cfg
	}
	get("album/"+albumID, http.StatusOK)
	get("track/"+trackID, http.StatusOK)
	get("album/missing", http.StatusNotFound)
	get("book/"+bookID, http.StatusNotFound)
	file, err := os.Create(filepath.Join(spoken, "folder.png"))
	if err != nil {
		t.Fatal(err)
	}
	if err := png.Encode(file, image.NewRGBA(image.Rect(0, 0, 500, 1000))); err != nil {
		t.Fatal(err)
	}
	if err := file.Close(); err != nil {
		t.Fatal(err)
	}
	cfg := get("book/"+bookID, http.StatusOK)
	if cfg.Width != 384 || cfg.Height != 768 {
		t.Fatalf("unexpected sidecar dimensions: %dx%d", cfg.Width, cfg.Height)
	}
	if cfg = get("book/"+bookID+"?size=162", http.StatusOK); cfg.Width != 96 || cfg.Height != 192 {
		t.Fatalf("unexpected small dimensions: %dx%d", cfg.Width, cfg.Height)
	}
	get("book/"+bookID+"?size=0", http.StatusBadRequest)

	ask := func(tag string) *httptest.ResponseRecorder {
		t.Helper()
		w := httptest.NewRecorder()
		r := httptest.NewRequestWithContext(t.Context(), http.MethodGet, APIBase+"/library/covers/book/"+bookID, nil)
		if tag != "" {
			r.Header.Set("If-None-Match", tag)
		}
		app.ServeHTTP(w, r)
		return w
	}
	first := ask("")
	tag := first.Header().Get("ETag")
	if len(tag) != 66 || tag[0] != '"' || first.Header().Get("Cache-Control") != "private, max-age=86400" {
		t.Fatalf("cover can't be kept: %v", first.Header())
	}
	if again := ask(tag); again.Code != http.StatusNotModified || again.Body.Len() != 0 || again.Header().Get("ETag") != tag {
		t.Fatalf("known cover: status %d, %d bytes", again.Code, again.Body.Len())
	}
	if stale := ask(`"old"`); stale.Code != http.StatusOK || stale.Body.Len() == 0 {
		t.Fatalf("stale cover: status %d", stale.Code)
	}
}
