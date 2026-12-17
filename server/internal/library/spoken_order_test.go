package library

import (
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func TestSpokenMetadataAndPlaybackUseTheSameNaturalOrder(t *testing.T) {
	ctx := t.Context()
	s := store{db: testDatabase(t)}
	roots, err := s.configure(ctx, []config.LibraryRoot{{Path: t.TempDir(), Kind: config.Spoken}})
	if err != nil {
		t.Fatal(err)
	}
	changes := []fileChange{
		{file: indexedFile{path: "Tale/Part 10.mp3", Result: probe.Result{Tags: probe.Tags{Album: "Later title", Artist: "Later artist"}}}},
		{file: indexedFile{path: "Tale/Part 2.mp3", Result: probe.Result{
			Tags: probe.Tags{Album: "Opening title", Artist: "Opening artist"}, RawTags: map[string][]string{"author": {"Opening author"}},
		}}},
		{file: indexedFile{path: "Tale/Epilogue.mp3", Result: probe.Result{Tags: probe.Tags{Disc: 2, Track: 1}}}},
	}
	if err := s.applyBatch(ctx, roots[0], 1, changes); err != nil {
		t.Fatal(err)
	}
	books, err := s.browse().Books(ctx, 10, 0)
	if err != nil || len(books) != 1 || books[0].Title != "Opening title" || books[0].Artist == nil ||
		*books[0].Artist != "Opening artist" || books[0].Author == nil || *books[0].Author != "Opening author" || books[0].Folder != nil {
		t.Fatalf("book shelf = %+v, %v", books, err)
	}
	detail, err := s.browse().Book(ctx, books[0].Id)
	if err != nil {
		t.Fatal(err)
	}
	var titles []string
	for _, part := range detail.Parts {
		titles = append(titles, part.Title)
	}
	if !slices.Equal(titles, []string{"Part 2", "Part 10", "Epilogue"}) {
		t.Fatalf("part order = %v", titles)
	}
}

func TestM4BBooksStaySeparateAndFolderUsesTaggedThenNaturalOrder(t *testing.T) {
	ctx := t.Context()
	s := store{db: testDatabase(t)}
	roots, err := s.configure(ctx, []config.LibraryRoot{{Path: t.TempDir(), Kind: config.Spoken}})
	if err != nil {
		t.Fatal(err)
	}
	if err := s.applyBatch(ctx, roots[0], 1, []fileChange{
		{file: indexedFile{path: "Tale/Part 10.m4b"}},
		{file: indexedFile{path: "Tale/Part 2.m4b"}},
		{file: indexedFile{path: "Tale/Prologue.m4b", Result: probe.Result{Tags: probe.Tags{Track: 1}}}},
		{file: indexedFile{path: "Tale/Nested/Elsewhere.m4b"}},
		{file: indexedFile{path: "Tale sequel/Another.m4b"}},
		{file: indexedFile{path: "Root 1.m4b"}},
		{file: indexedFile{path: "Root 2.m4b"}},
	}); err != nil {
		t.Fatal(err)
	}
	books, err := s.browse().Books(ctx, 10, 0)
	if err != nil || len(books) != 7 {
		t.Fatalf("separate books = %+v, %v", books, err)
	}
	for _, b := range books {
		members := slices.Contains([]string{"Prologue", "Part 2", "Part 10"}, b.Title)
		if b.PartCount != 1 || members != (b.Folder != nil) {
			t.Fatalf("unexpected book: %+v", b)
		}
	}
	folder, err := s.browse().StoryFolder(ctx, roots[0].id, "Tale")
	if err != nil {
		t.Fatal(err)
	}
	var titles []string
	for _, story := range folder.Stories {
		titles = append(titles, story.Book.Title)
		if len(story.Parts) != 1 || story.Parts[0].BookId == nil || *story.Parts[0].BookId != story.Book.Id {
			t.Fatalf("story did not retain its own file: %+v", story)
		}
	}
	if !slices.Equal(titles, []string{"Prologue", "Part 2", "Part 10"}) {
		t.Fatalf("folder book order = %v", titles)
	}
}

func TestFolderAudioIncludesStoryOrderAcrossPages(t *testing.T) {
	ctx := t.Context()
	s := store{db: testDatabase(t)}
	roots, err := s.configure(ctx, []config.LibraryRoot{{Path: t.TempDir(), Kind: config.Spoken}})
	if err != nil {
		t.Fatal(err)
	}
	var changes []fileChange
	for _, file := range []indexedFile{
		{path: "Tale/Part 10.m4b"},
		{path: "Tale/Part 2.m4b"},
		{path: "Tale/Prologue.m4b", Result: probe.Result{Tags: probe.Tags{Track: 1}}},
		{path: "Tale/Disc Two.m4b", Result: probe.Result{Tags: probe.Tags{Disc: 2, Track: 1}}},
		{path: "Tale/Nested/Part 1.m4b"},
		{path: "Root 10.m4b"},
		{path: "Root 2.m4b"},
	} {
		changes = append(changes, fileChange{file: file})
	}
	if err := s.applyBatch(ctx, roots[0], 1, changes); err != nil {
		t.Fatal(err)
	}
	want := map[string]int{"Prologue": 0, "Part 2": 1, "Part 10": 2, "Disc Two": 3, "Part 1": 0, "Root 2": 0, "Root 10": 1}
	var after string
	for range len(want) {
		page, err := s.browse().FolderAudio(ctx, 1, after, true)
		if err != nil || len(page) == 0 {
			t.Fatalf("folder page after %q: %+v, %v", after, page, err)
		}
		song := page[0]
		index, ok := want[song.Track.Title]
		if !ok || song.FolderStoryIndex == nil || *song.FolderStoryIndex != index {
			t.Fatalf("%s: folder index = %v, want %d", song.Track.Title, song.FolderStoryIndex, index)
		}
		after = song.Track.Id
	}
}
