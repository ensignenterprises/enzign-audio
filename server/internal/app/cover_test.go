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
}
