package app

import (
	"net/http"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestArtistDetailSearchAndSpokenFolderListing(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	for _, sql := range []string{
		`INSERT INTO library_artists VALUES ('performer', 'performer', 'Performer')`,
		`UPDATE library_tracks SET artist_id = 'performer', artist = 'Performer' WHERE id = 'track-1'`,
		`UPDATE library_tracks SET album_artist_id = 'performer', collection_artist = 'Performer' WHERE id = 'track-2'`,
	} {
		if _, err := h.db.ExecContext(t.Context(), sql); err != nil {
			t.Fatal(err)
		}
	}
	h.addMember("Listener")
	token, _ := h.pair("Listener")
	var artist apigen.LibraryArtistTracksPage
	h.do(token, http.MethodGet, "/library/artists/performer/tracks?limit=1", "", http.StatusOK, &artist)
	if artist.Artist.Name != "Performer" || len(artist.Items) != 1 || artist.NextOffset == nil {
		t.Fatalf("paged artist tracks: %+v", artist)
	}
	artist = apigen.LibraryArtistTracksPage{}
	h.do(token, http.MethodGet, "/library/artists/performer/tracks?q=tw&limit=1", "", http.StatusOK, &artist)
	if len(artist.Items) != 1 || artist.Items[0].Id != "track-2" || artist.Items[0].ArtistId == nil ||
		*artist.Items[0].ArtistId != "performer" || artist.Items[0].MediaUrl == "" || artist.NextOffset != nil {
		t.Fatalf("filtered artist tracks: %+v", artist)
	}
	h.do(token, http.MethodGet, "/library/artists/missing/tracks", "", http.StatusNotFound, nil)
	var spoken apigen.LibraryMusicPage
	h.do(token, http.MethodGet, "/library/music?kind=spoken&limit=1", "", http.StatusOK, &spoken)
	if len(spoken.Items) != 1 || spoken.NextAfter == nil || spoken.Items[0].Track.Id != "part-1" ||
		spoken.Items[0].Track.BookId == nil || *spoken.Items[0].Track.BookId != "book-1" ||
		len(spoken.Items[0].Folders) != 1 || spoken.Items[0].Folders[0] != "b" || spoken.Items[0].PartIndex == nil || *spoken.Items[0].PartIndex != 0 {
		t.Fatalf("spoken folder page: %+v", spoken)
	}
	h.do(token, http.MethodGet, "/library/music?kind=unknown", "", http.StatusBadRequest, nil)
}

func TestFormerStoryIDWorksThroughTheGeneratedRouter(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	if _, err := h.db.ExecContext(t.Context(), `INSERT INTO library_book_aliases VALUES ('earlier', 'book-1')`); err != nil {
		t.Fatal(err)
	}
	h.addMember("Listener")
	token, _ := h.pair("Listener")
	var book apigen.LibraryBookDetail
	h.do(token, http.MethodGet, "/library/books/earlier", "", http.StatusOK, &book)
	if book.Book.Id != "book-1" || len(book.Parts) != 2 || book.PreviousIds == nil || len(*book.PreviousIds) != 1 {
		t.Fatalf("book through old ID: %+v", book)
	}
	h.do(token, http.MethodPut, "/me/progress/book/earlier", `{"trackId":"part-2","positionMs":42}`, http.StatusOK, nil)
	var progress apigen.Progress
	h.do(token, http.MethodGet, "/me/progress/book/book-1", "", http.StatusOK, &progress)
	if progress.Id != "book-1" || progress.TrackId != "part-2" || progress.PositionMs != 42 {
		t.Fatalf("canonical progress: %+v", progress)
	}
	h.do(token, http.MethodPut, "/me/bookmarks/earlier/note", `{"trackId":"part-2","positionMs":42,"label":"Test","note":""}`, http.StatusNoContent, nil)
	var bookmarks apigen.SpokenBookmarkList
	h.do(token, http.MethodGet, "/me/bookmarks/book-1", "", http.StatusOK, &bookmarks)
	if len(bookmarks.Items) != 1 || bookmarks.Items[0].Position.TrackId != "part-2" {
		t.Fatalf("canonical bookmarks: %+v", bookmarks)
	}
	h.do(token, http.MethodDelete, "/me/bookmarks/earlier/note", "", http.StatusNoContent, nil)
	h.do(token, http.MethodGet, "/me/bookmarks/book-1", "", http.StatusOK, &bookmarks)
	if len(bookmarks.Items) != 0 {
		t.Fatalf("deleted bookmarks: %+v", bookmarks)
	}
	h.do(token, http.MethodPut, "/me/favorites/book/earlier", "", http.StatusNoContent, nil)
	var favorites apigen.FavoriteList
	h.do(token, http.MethodGet, "/me/favorites", "", http.StatusOK, &favorites)
	if len(favorites.Items) != 1 || favorites.Items[0].Id != "book-1" {
		t.Fatalf("canonical favorites: %+v", favorites)
	}
}
