package ebooks

import (
	"errors"
	"os"
	"path/filepath"
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Apps from before bookmarks don't send them. Their saves must not remove any.
func TestBookmarksSurviveASaveWithoutThem(t *testing.T) {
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
	if err := os.WriteFile(filepath.Join(dir, "Synthetic Book.txt"), []byte("Synthetic text."), 0o600); err != nil {
		t.Fatal(err)
	}
	s := New(dir, database)
	page, err := s.list(ctx, apigen.ListEbooksParams{})
	if err != nil || len(page.Items) != 1 {
		t.Fatalf("shelf = %+v, %v", page, err)
	}
	id := page.Items[0].Id

	state, err := s.load(ctx, "p", id)
	if err != nil || state.Bookmarks == nil || len(*state.Bookmarks) != 0 {
		t.Fatalf("unread book = %+v, %v", state, err)
	}
	state.Bookmarks = nil
	if state, err = s.save(ctx, "p", id, state); err != nil || state.Bookmarks == nil || len(*state.Bookmarks) != 0 {
		t.Fatalf("first save of an older app = %+v, %v", state, err)
	}

	want := []apigen.EbookBookmark{{Chapter: 1, Item: 2, Offset: 3}, {Chapter: 1, Item: 2, Offset: 9}}
	state.Bookmarks = &want
	if state, err = s.save(ctx, "p", id, state); err != nil {
		t.Fatal(err)
	}
	stale := state
	state.Bookmarks, state.Chapter = nil, 4
	state, err = s.save(ctx, "p", id, state)
	if err != nil || state.Chapter != 4 || state.Bookmarks == nil || !slices.Equal(*state.Bookmarks, want) {
		t.Fatalf("answer to an older app = %+v, %v", state, err)
	}
	if state, err = s.load(ctx, "p", id); err != nil || !slices.Equal(*state.Bookmarks, want) {
		t.Fatalf("stored = %+v, %v", state, err)
	}
	stale.Bookmarks = nil
	if _, err := s.save(ctx, "p", id, stale); !errors.Is(err, conflict) {
		t.Fatalf("stale save = %v", err)
	}
	state.Bookmarks = &[]apigen.EbookBookmark{}
	if state, err = s.save(ctx, "p", id, state); err != nil || len(*state.Bookmarks) != 0 {
		t.Fatalf("removing the bookmarks = %+v, %v", state, err)
	}
}

func TestBookmarksAreChecked(t *testing.T) {
	place := apigen.EbookBookmark{Chapter: 1, Item: 2, Offset: 3}
	tooMany := make([]apigen.EbookBookmark, 101)
	for i := range tooMany {
		tooMany[i].Offset = i
	}
	for name, bookmarks := range map[string][]apigen.EbookBookmark{
		"duplicate": {place, place},
		"negative":  {{Chapter: -1}},
		"too many":  tooMany,
	} {
		if validReading(apigen.EbookReading{Marks: []apigen.EbookMark{}, Bookmarks: &bookmarks}) {
			t.Errorf("%s: accepted", name)
		}
	}
	if !validReading(apigen.EbookReading{Marks: []apigen.EbookMark{}, Bookmarks: &[]apigen.EbookBookmark{place}}) {
		t.Error("a single bookmark was refused")
	}
}
