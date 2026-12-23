package library

import (
	"context"
	"errors"
	"os"
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// moveLibrary is a scanned library: a file's content is its title.
func moveLibrary(t *testing.T) *Service {
	t.Helper()
	music, spoken := t.TempDir(), t.TempDir()
	putSyntheticFile(t, music, "Tapes/a.mp3", "Farm")
	putSyntheticFile(t, music, "Tapes/b.mp3", "Harvest")
	putSyntheticFile(t, music, "Tapes/c.mp3", "Song")
	putSyntheticFile(t, spoken, "Book/1.mp3", "One")
	putSyntheticFile(t, spoken, "Book/2.mp3", "Two")
	prober := probeFileFunc(func(_ context.Context, file *os.File) (probe.Result, error) {
		title := make([]byte, 100)
		n, _ := file.Read(title)
		gain := -3.0
		return probe.Result{Codec: "mp3", Tags: probe.Tags{Title: string(title[:n]), Artist: "Singer", GainDB: &gain}}, nil
	})
	s := newTestService(t, testDatabase(t), []config.LibraryRoot{{Path: music, Kind: config.Music}, {Path: spoken, Kind: config.Spoken}}, prober)
	completedScan(t, s, latestScan(t, s).Id)
	return s
}

// shelves lists the titles of the tracks in each album and book.
func shelves(t *testing.T, s *Service) (albums, books map[string][]string, ids map[string]string) {
	t.Helper()
	albums, books, ids = map[string][]string{}, map[string][]string{}, map[string]string{}
	albumList, err := s.store.browse().Albums(t.Context(), 100, 0)
	if err != nil {
		t.Fatal(err)
	}
	for _, album := range albumList {
		detail, err := s.store.browse().Album(t.Context(), album.Id)
		if err != nil {
			t.Fatal(err)
		}
		ids[album.Title] = album.Id
		for _, track := range detail.Tracks {
			albums[album.Title] = append(albums[album.Title], track.Title)
			ids[track.Title] = track.Id
		}
	}
	bookList, err := s.store.browse().Books(t.Context(), 100, 0)
	if err != nil {
		t.Fatal(err)
	}
	for _, book := range bookList {
		detail, err := s.store.browse().Book(t.Context(), book.Id)
		if err != nil {
			t.Fatal(err)
		}
		ids[book.Title] = book.Id
		for _, track := range detail.Parts {
			books[book.Title] = append(books[book.Title], track.Title)
			if track.GainDb != nil {
				t.Errorf("story part %q has a music level", track.Title)
			}
			if _, ok := ids[track.Title]; !ok {
				ids[track.Title] = track.Id
			}
		}
	}
	return albums, books, ids
}

func (s *Service) mustMove(t *testing.T, item apigen.MoveLibraryItemParamsKind, id string, kind config.LibraryKind) string {
	t.Helper()
	group, err := s.store.move(t.Context(), item, id, kind)
	if err != nil {
		t.Fatal(err)
	}
	return group
}

func TestSongBecomesItsOwnStoryAndStaysOne(t *testing.T) {
	s := moveLibrary(t)
	_, _, before := shelves(t, s)
	for _, title := range []string{"Farm", "Harvest"} {
		group := s.mustMove(t, apigen.MoveLibraryItemParamsKindTrack, before[title], config.Spoken)
		book, err := s.store.browse().Book(t.Context(), group)
		if err != nil || len(book.Parts) != 1 || book.Parts[0].Id != before[title] {
			t.Fatalf("%s is in %+v, %v", title, book, err)
		}
	}
	check := func(when string) {
		t.Helper()
		albums, books, _ := shelves(t, s)
		if !slices.Equal(albums["Tapes"], []string{"Song"}) || len(books) != 3 ||
			!slices.Equal(books["Farm"], []string{"Farm"}) || !slices.Equal(books["Harvest"], []string{"Harvest"}) {
			t.Fatalf("%s: albums %v, books %v", when, albums, books)
		}
	}
	check("after moving")
	rescan(t, s)
	check("after a scan")
	scan, err := s.startScan(scanOptions{full: true})
	if err != nil {
		t.Fatal(err)
	}
	completedScan(t, s, scan.Id)
	check("after reading every file again")

	// Moving it back restores its album, and the last song leaving an album removes it.
	s.mustMove(t, apigen.MoveLibraryItemParamsKindTrack, before["Farm"], config.Music)
	s.mustMove(t, apigen.MoveLibraryItemParamsKindTrack, before["Song"], config.Spoken)
	albums, books, _ := shelves(t, s)
	if !slices.Equal(albums["Tapes"], []string{"Farm"}) || books["Farm"] != nil || books["Song"] == nil {
		t.Fatalf("albums %v, books %v", albums, books)
	}
}

func TestAlbumBecomesOneStoryAndBack(t *testing.T) {
	s := moveLibrary(t)
	_, _, before := shelves(t, s)
	group := s.mustMove(t, apigen.MoveLibraryItemParamsKindAlbum, before["Tapes"], config.Spoken)
	rescan(t, s)
	albums, books, ids := shelves(t, s)
	if len(albums) != 0 || !slices.Equal(books["Tapes"], []string{"Farm", "Harvest", "Song"}) || ids["Tapes"] != group {
		t.Fatalf("albums %v, books %v", albums, books)
	}
	if again := s.mustMove(t, apigen.MoveLibraryItemParamsKindBook, group, config.Spoken); again != group {
		t.Fatalf("moving a story to stories put it in %q, want %q", again, group)
	}
	// Favorites and positions belong to an ID, so both have to come back.
	if back := s.mustMove(t, apigen.MoveLibraryItemParamsKindBook, group, config.Music); back != before["Tapes"] {
		t.Errorf("the album came back as %q, want %q", back, before["Tapes"])
	}
	if albums, books, _ = shelves(t, s); len(albums["Tapes"]) != 3 || books["Tapes"] != nil {
		t.Fatalf("albums %v, books %v", albums, books)
	}
	if again := s.mustMove(t, apigen.MoveLibraryItemParamsKindAlbum, before["Tapes"], config.Spoken); again != group {
		t.Errorf("the story came back as %q, want %q", again, group)
	}
}

func TestBrokenFilesMoveWithTheirAlbum(t *testing.T) {
	s := moveLibrary(t)
	_, _, before := shelves(t, s)
	if _, err := s.store.db.ExecContext(t.Context(), `UPDATE library_tracks SET invalid_media = 1 WHERE id = ?`, before["Farm"]); err != nil {
		t.Fatal(err)
	}
	if _, err := s.store.move(t.Context(), apigen.MoveLibraryItemParamsKindTrack, before["Farm"], config.Spoken); !errors.Is(err, errNotFound) {
		t.Fatalf("a broken file moved by itself: %v", err)
	}
	s.mustMove(t, apigen.MoveLibraryItemParamsKindAlbum, before["Tapes"], config.Spoken)
	rescan(t, s) // The file is readable again.
	if _, books, _ := shelves(t, s); !slices.Equal(books["Tapes"], []string{"Farm", "Harvest", "Song"}) {
		t.Fatalf("books %v", books)
	}
}

func TestStoryBecomesAnAlbum(t *testing.T) {
	s := moveLibrary(t)
	_, _, before := shelves(t, s)
	album := s.mustMove(t, apigen.MoveLibraryItemParamsKindBook, before["Book"], config.Music)
	rescan(t, s)
	albums, books, _ := shelves(t, s)
	if !slices.Equal(albums["Book"], []string{"One", "Two"}) || len(books) != 0 {
		t.Fatalf("albums %v, books %v", albums, books)
	}
	if back := s.mustMove(t, apigen.MoveLibraryItemParamsKindAlbum, album, config.Spoken); back != before["Book"] {
		t.Errorf("the story came back as %q, want %q", back, before["Book"])
	}
}

func TestMovingSomethingUnknownFails(t *testing.T) {
	s := moveLibrary(t)
	for _, kind := range []apigen.MoveLibraryItemParamsKind{"album", "book", "track", "artist"} {
		if _, err := s.store.move(t.Context(), kind, "missing", config.Spoken); !errors.Is(err, errNotFound) {
			t.Errorf("moving a missing %s: %v", kind, err)
		}
	}
}
