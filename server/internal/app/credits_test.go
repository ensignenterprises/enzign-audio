package app

import (
	"net/http"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestBookCredits(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	h.addMember("Listener")
	member, _ := h.pair("Listener")
	if _, err := h.db.ExecContext(t.Context(), `UPDATE library_tracks SET raw_tags='{"AUTHOR":["Writer"],"Narrator":["Reader"],"series":["Collection"],"series-index":["2.5"]}' WHERE id='part-1'`); err != nil {
		t.Fatal(err)
	}
	var page apigen.LibraryBookPage
	var detail apigen.LibraryBookDetail
	h.do(member, http.MethodGet, "/library/books", "", http.StatusOK, &page)
	h.do(member, http.MethodGet, "/library/books/book-1", "", http.StatusOK, &detail)
	if len(page.Items) != 1 {
		t.Fatal("missing book")
	}
	for _, b := range []apigen.LibraryBook{page.Items[0], detail.Book} {
		if b.Author == nil || *b.Author != "Writer" || b.Narrator == nil || *b.Narrator != "Reader" ||
			b.Series == nil || *b.Series != "Collection" || b.SeriesIndex == nil || *b.SeriesIndex != 2.5 {
			t.Fatalf("credits = %+v", b)
		}
	}
}
