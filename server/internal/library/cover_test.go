package library

import (
	"bytes"
	"image"
	"image/jpeg"
	"image/png"
	"os"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/filecache"
)

func TestSidecarRejectsCorruptImagesAndLinks(t *testing.T) {
	dir := t.TempDir()
	track := playbackTrack{root: dir, path: "track.mp3"}
	covers := &coverService{slots: make(chan struct{}, 1)}
	find := func() (cover, error) {
		return covers.sidecar(t.Context(), track, 768, func(string) bool { return false })
	}
	if err := os.WriteFile(filepath.Join(dir, "cover.jpg"), []byte("broken"), 0o600); err != nil {
		t.Fatal(err)
	}
	if found, err := find(); err == nil || len(found.data) > 0 {
		t.Fatal("accepted corrupt sidecar")
	}
	file, err := os.Create(filepath.Join(dir, "private.jpg"))
	if err != nil {
		t.Fatal(err)
	}
	if err := jpeg.Encode(file, image.NewGray(image.Rect(0, 0, 16, 16)), nil); err != nil {
		t.Fatal(err)
	}
	if err := file.Close(); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink("private.jpg", filepath.Join(dir, "folder.jpg")); err != nil {
		t.Skip("symlinks unavailable")
	}
	if found, err := find(); err == nil || len(found.data) > 0 {
		t.Fatal("followed a sidecar symlink")
	}
}

func TestThumbnailSizes(t *testing.T) {
	for pixels, want := range map[int]int{1: 192, 192: 192, 193: 384, 384: 384, 500: 768, 4000: 768} {
		if got := thumbnailEdge(&pixels); got != want {
			t.Errorf("%d pixels: got %d", pixels, got)
		}
	}
	if got := thumbnailEdge(nil); got != 768 {
		t.Errorf("older apps got %d", got)
	}
	var picture bytes.Buffer
	if err := png.Encode(&picture, image.NewGray(image.Rect(0, 0, 1000, 250))); err != nil {
		t.Fatal(err)
	}
	for edge, data := range thumbnails(picture.Bytes()) {
		if cfg, err := jpeg.DecodeConfig(bytes.NewReader(data)); err != nil || cfg.Width != edge || cfg.Height != edge/4 {
			t.Errorf("%d: %dx%d %v", edge, cfg.Width, cfg.Height, err)
		}
	}
	picture.Reset()
	if err := png.Encode(&picture, image.NewGray(image.Rect(0, 0, 40, 20))); err != nil {
		t.Fatal(err)
	}
	for edge, data := range thumbnails(picture.Bytes()) {
		if cfg, err := jpeg.DecodeConfig(bytes.NewReader(data)); err != nil || cfg.Width != 40 {
			t.Errorf("enlarged a small cover to %d for %d: %v", cfg.Width, edge, err)
		}
	}
}

func TestCoversAreReadOnce(t *testing.T) {
	cache, err := filecache.Open(t.TempDir(), 1<<20)
	if err != nil {
		t.Fatal(err)
	}
	covers := &coverService{slots: make(chan struct{}, 1), cache: cache}
	var picture bytes.Buffer
	if err := png.Encode(&picture, image.NewGray(image.Rect(0, 0, 800, 800))); err != nil {
		t.Fatal(err)
	}
	reads := 0
	load := func() []byte { reads++; return picture.Bytes() }
	nothing := func(string) bool { return false }
	small, err := covers.prepare(t.Context(), "v1", 192, nothing, load)
	if err != nil || len(small.data) == 0 {
		t.Fatalf("no cover: %v", err)
	}
	large, err := covers.prepare(t.Context(), "v1", 768, nothing, load)
	if err != nil || len(large.data) <= len(small.data) || large.tag == small.tag || reads != 1 {
		t.Fatalf("read %d times, sizes %d and %d: %v", reads, len(small.data), len(large.data), err)
	}
	same, err := covers.prepare(t.Context(), "v1", 192, func(tag string) bool { return tag == small.tag }, load)
	if err != nil || same.tag != small.tag || same.data != nil || reads != 1 {
		t.Fatalf("sent a known cover again: %v", err)
	}
	// A retagged file is another picture.
	if changed, err := covers.prepare(t.Context(), "v2", 192, nothing, load); err != nil || changed.tag == small.tag || reads != 2 {
		t.Fatalf("kept the old cover after %d reads: %v", reads, err)
	}
	if none, err := covers.prepare(t.Context(), "v3", 192, nothing, func() []byte { return []byte("broken") }); err != nil || none.tag != "" {
		t.Fatalf("accepted a broken picture: %v", err)
	}
}
