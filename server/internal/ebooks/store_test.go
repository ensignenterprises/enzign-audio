package ebooks

import (
	"errors"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestReadingCompareAndSwap(t *testing.T) {
	ctx := t.Context()
	database, err := db.Open(filepath.Join(t.TempDir(), "reading.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = database.Close() }()
	if _, err := database.ExecContext(ctx, `INSERT INTO profiles VALUES ('p', 'Reader', 'reader', 'member', 1, 1)`); err != nil {
		t.Fatal(err)
	}
	s := New(t.TempDir(), database)
	initial, err := s.reading(ctx, "p", "a", "a.txt")
	if err != nil || initial.Revision != 0 || initial.Marks == nil {
		t.Fatal("missing initial state")
	}
	for revision := range 2 {
		ch := make(chan error, 2)
		for _, note := range []string{"first", "second"} {
			go func() {
				_, err := s.writeReading(ctx, "p", "a", "a.txt", apigen.EbookReading{Revision: revision, Marks: []apigen.EbookMark{{Note: note}}})
				ch <- err
			}()
		}
		a, b := <-ch, <-ch
		if a != nil {
			a, b = b, a
		}
		if a != nil || !errors.Is(b, conflict) {
			t.Fatalf("concurrent saves: %v, %v", a, b)
		}
		state, err := s.reading(ctx, "p", "a", "a.txt")
		if err != nil || state.Revision != revision+1 || len(state.Marks) != 1 {
			t.Fatalf("invalid state: %+v, %v", state, err)
		}
	}
}
