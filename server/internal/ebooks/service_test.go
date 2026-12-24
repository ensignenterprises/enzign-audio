package ebooks

import (
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestShelfRejectsLinksAndOldVersions(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "Test.EPUB")
	if err := os.WriteFile(path, []byte("first"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(path, filepath.Join(dir, "link.epub")); err != nil {
		t.Skip("symlinks unsupported")
	}
	database, err := db.Open(filepath.Join(t.TempDir(), "shelf.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = database.Close() }()
	s := New(dir, database)
	page, err := s.list(t.Context(), apigen.ListEbooksParams{})
	if err != nil || len(page.Items) != 1 || page.Items[0].Title != "Test" {
		t.Fatalf("unexpected shelf: %v %v", page, err)
	}
	if err := os.WriteFile(path, []byte("second"), 0600); err != nil {
		t.Fatal(err)
	}
	for _, id := range []string{page.Items[0].Id, "../Test.EPUB", "Test.EPUB"} {
		if _, _, err := s.open(t.Context(), id); !errors.Is(err, missing) {
			t.Fatalf("invalid ID: %v", err)
		}
	}
}
