package library

import (
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func TestSpokenFolderPartsUseTagsThenNaturalFileNames(t *testing.T) {
	ctx := t.Context()
	s := store{db: testDatabase(t)}
	roots, err := s.configure(ctx, []config.LibraryRoot{{Path: t.TempDir(), Kind: config.Spoken}})
	if err != nil {
		t.Fatal(err)
	}
	changes := []fileChange{
		{file: indexedFile{path: "Tale/Part 10.m4b"}},
		{file: indexedFile{path: "Tale/Part 2.m4b"}},
		{file: indexedFile{path: "Tale/Prologue.mp3", Result: probe.Result{Tags: probe.Tags{Track: 1}}}},
		{file: indexedFile{path: "Tale/Afterword.m4b", Result: probe.Result{Tags: probe.Tags{Disc: 2, Track: 1}}}},
		{file: indexedFile{path: "Standalone.m4b"}},
	}
	if err := s.applyBatch(ctx, roots[0], 1, changes); err != nil {
		t.Fatal(err)
	}
	books, err := s.browse().Books(ctx, 10, 0)
	if err != nil || len(books) != 2 || books[0].Title != "Standalone" || books[1].Title != "Tale" {
		t.Fatalf("book shelf = %+v, %v", books, err)
	}
	detail, err := s.browse().Book(ctx, books[1].Id)
	if err != nil {
		t.Fatal(err)
	}
	var titles []string
	for _, part := range detail.Parts {
		titles = append(titles, part.Title)
		if part.BookId == nil || *part.BookId != detail.Book.Id {
			t.Fatalf("wrong book for part %+v", part)
		}
	}
	if !slices.Equal(titles, []string{"Prologue", "Part 2", "Part 10", "Afterword"}) {
		t.Fatalf("part order = %v", titles)
	}
}
