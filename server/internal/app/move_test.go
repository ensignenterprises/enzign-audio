package app

import (
	"net/http"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestOnlyAnAdminMovesASongToStories(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	h.addMember("Listener")
	member, _ := h.pair("Listener")
	const path, body = "/library/placements/track/track-1", `{"kind":"spoken"}`
	h.do(member, http.MethodPut, path, body, http.StatusForbidden, nil)
	h.do("", http.MethodPut, "/library/placements/track/missing", body, http.StatusNotFound, nil)
	h.do("", http.MethodPut, "/library/placements/artist/track-1", body, http.StatusBadRequest, nil)
	h.do("", http.MethodPut, path, `{"kind":"video"}`, http.StatusBadRequest, nil)

	h.do(member, http.MethodPut, "/me/favorites/track/track-1", "", http.StatusNoContent, nil)
	var moved apigen.LibraryPlacement
	h.do("", http.MethodPut, path, body, http.StatusOK, &moved)
	var book apigen.LibraryBookDetail
	h.do(member, http.MethodGet, "/library/books/"+moved.ItemId, "", http.StatusOK, &book)
	if moved.Kind != apigen.LibraryKindSpoken || len(book.Parts) != 1 || book.Parts[0].Id != "track-1" || book.Parts[0].MediaUrl == "" {
		t.Fatalf("moved to %+v: %+v", moved, book)
	}
	var favorites apigen.FavoriteList
	h.do(member, http.MethodGet, "/me/favorites", "", http.StatusOK, &favorites)
	if len(favorites.Items) != 1 {
		t.Fatalf("the favorite was lost: %+v", favorites)
	}

	// Moving a story by mistake must not lose anyone's place in it. The story
	// is in a folder for stories, grouped as a scan would do it.
	for _, query := range []string{
		`UPDATE library_roots SET kind = 'spoken'`, `UPDATE library_books SET group_key = 'folder:b' WHERE id = 'book-1'`,
	} {
		if _, err := h.db.ExecContext(t.Context(), query); err != nil {
			t.Fatal(err)
		}
	}
	h.do(member, http.MethodPut, "/me/progress/book/book-1", `{"trackId":"part-2","positionMs":42}`, http.StatusOK, nil)
	h.do("", http.MethodPut, "/library/placements/book/book-1", `{"kind":"music"}`, http.StatusOK, &moved)
	h.do("", http.MethodPut, "/library/placements/album/"+moved.ItemId, body, http.StatusOK, &moved)
	var progress apigen.Progress
	h.do(member, http.MethodGet, "/me/progress/book/"+moved.ItemId, "", http.StatusOK, &progress)
	if progress.PositionMs != 42 {
		t.Fatalf("the place in the story was lost: %+v", progress)
	}
}
