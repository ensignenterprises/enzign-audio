package ebooks

import (
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

type zeroes struct{}

func (zeroes) Read(p []byte) (int, error) { clear(p); return len(p), nil }

func TestUploadIsBoundedAndNeverReplaces(t *testing.T) {
	dir := t.TempDir()
	s := New(dir, nil)
	for _, name := range []string{"../file.txt", "/file.txt", "a\\b.txt", ".a.txt", "a.zip", "a:unsafe.pdf", "a\n.txt", " .txt", strings.Repeat("a", 200) + ".txt"} {
		if _, err := s.upload(t.Context(), name, strings.NewReader("book")); !errors.Is(err, badBook) {
			t.Fatalf("invalid name accepted: %q", name)
		}
	}
	if _, err := s.upload(t.Context(), "empty.pdf", strings.NewReader("")); !errors.Is(err, badBook) {
		t.Fatal(err)
	}
	if _, err := s.upload(t.Context(), "long.pdf", io.LimitReader(zeroes{}, httpx.MaxEbookBytes+1)); !errors.Is(err, tooLarge) {
		t.Fatal(err)
	}
	if entries, err := os.ReadDir(dir); err != nil || len(entries) != 0 {
		t.Fatal("failed upload left partial files")
	}
	if _, err := s.upload(t.Context(), "a.epub", strings.NewReader("first")); err != nil {
		t.Fatal(err)
	}
	if _, err := s.upload(t.Context(), "a.epub", strings.NewReader("second")); !errors.Is(err, exists) {
		t.Fatal(err)
	}
	if data, err := os.ReadFile(filepath.Join(dir, "a.epub")); err != nil || string(data) != "first" {
		t.Fatal("replaced existing book")
	}
}
