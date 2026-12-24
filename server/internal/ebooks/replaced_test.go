package ebooks

import (
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Copying a book onto the shelf again, or restoring it from a backup, changes
// its modification time. The reader's place and highlights must survive that.
func TestReadingSurvivesReplacedFile(t *testing.T) {
	ctx := t.Context()
	database, err := db.Open(filepath.Join(t.TempDir(), "reading.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = database.Close() }()
	if _, err := database.ExecContext(ctx, `INSERT INTO profiles VALUES ('p', 'Reader', 'reader', 'member', 1, 1)`); err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	file := filepath.Join(dir, "Synthetic Book.txt")
	if err := os.WriteFile(file, []byte("Chapter 1\n\nSynthetic text."), 0o600); err != nil {
		t.Fatal(err)
	}
	s := New(dir, database)
	only := func() string {
		t.Helper()
		page, err := s.list(ctx, apigen.ListEbooksParams{})
		if err != nil || len(page.Items) != 1 {
			t.Fatalf("shelf = %+v, %v", page, err)
		}
		return page.Items[0].Id
	}

	mark := apigen.EbookMark{Chapter: 2, Item: 1, Note: "Synthetic note"}
	if _, err := s.save(ctx, "p", only(), apigen.EbookReading{Chapter: 5, Item: 3, Percent: 40, Marks: []apigen.EbookMark{mark}}); err != nil {
		t.Fatal(err)
	}
	// Saved before the server kept filenames: opening the shelf adds them.
	if _, err := database.ExecContext(ctx, `UPDATE ebook_reading SET filename=NULL`); err != nil {
		t.Fatal(err)
	}
	only()
	later := time.Now().Add(time.Hour)
	if err := os.Chtimes(file, later, later); err != nil {
		t.Fatal(err)
	}

	id := only()
	state, err := s.load(ctx, "p", id)
	if err != nil || state.Chapter != 5 || state.Item != 3 || state.Percent != 40 || len(state.Marks) != 1 {
		t.Fatalf("place after the file was replaced = %+v, %v", state, err)
	}
	state.Chapter = 6
	if state, err = s.save(ctx, "p", id, state); err != nil || state.Chapter != 6 {
		t.Fatalf("saving after the file was replaced = %+v, %v", state, err)
	}
}
