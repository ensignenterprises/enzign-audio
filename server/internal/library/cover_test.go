package library

import (
	"image"
	"image/jpeg"
	"os"
	"path/filepath"
	"testing"
)

func TestSidecarRejectsCorruptImagesAndLinks(t *testing.T) {
	dir := t.TempDir()
	track := playbackTrack{root: dir, path: "track.mp3"}
	if err := os.WriteFile(filepath.Join(dir, "cover.jpg"), []byte("broken"), 0o600); err != nil {
		t.Fatal(err)
	}
	if data, err := sidecar(track); err == nil || len(data) > 0 {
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
	if data, err := sidecar(track); err == nil || len(data) > 0 {
		t.Fatal("followed a sidecar symlink")
	}
}
