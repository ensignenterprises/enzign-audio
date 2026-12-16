package app

import (
	"net/http"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestSpokenBookmarks(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	h.addMember("Test One")
	h.addMember("Test Two")
	one, _ := h.pair("Test One")
	tablet, _ := h.pair("Test One")
	two, _ := h.pair("Test Two")
	const list = "/me/bookmarks/book-1"
	const item = list + "/mark"
	const body = `{"trackId":"part-2","positionMs":42000,"label":"Clue","note":"Check again"}`
	h.do("", http.MethodGet, list, "", http.StatusForbidden, nil)
	h.do("", http.MethodPut, item, body, http.StatusForbidden, nil)
	h.do("", http.MethodDelete, item, "", http.StatusForbidden, nil)
	h.do(one, http.MethodPut, item, `{"trackId":"track-1","positionMs":1,"label":"","note":""}`, http.StatusNotFound, nil)
	h.do(one, http.MethodPut, item, `{"trackId":"part-2","positionMs":700001,"label":"","note":""}`, http.StatusBadRequest, nil)
	h.do(one, http.MethodPut, item, body, http.StatusNoContent, nil)
	h.do(one, http.MethodPut, item, body, http.StatusNoContent, nil)
	h.do(two, http.MethodDelete, item, "", http.StatusNoContent, nil)
	var got apigen.SpokenBookmarkList
	h.do(two, http.MethodGet, list, "", http.StatusOK, &got)
	if len(got.Items) != 0 {
		t.Fatal("another profile saw bookmarks")
	}
	h.do(tablet, http.MethodGet, list, "", http.StatusOK, &got)
	want := apigen.SpokenPosition{TrackId: "part-2", PositionMs: 42000, Label: "Clue", Note: "Check again"}
	if len(got.Items) != 1 || got.Items[0].Id != "mark" || got.Items[0].Position != want {
		t.Fatalf("bookmarks = %+v", got)
	}
	h.do(tablet, http.MethodDelete, item, "", http.StatusNoContent, nil)
	h.do(one, http.MethodGet, list, "", http.StatusOK, &got)
	if len(got.Items) != 0 {
		t.Fatal("bookmark still present")
	}
}
