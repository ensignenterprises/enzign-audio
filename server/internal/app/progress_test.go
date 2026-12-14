package app

import (
	"net/http"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestProgressAndRecents(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	h.addMember("Test One")
	h.addMember("Test Two")
	one, _ := h.pair("Test One")
	two, _ := h.pair("Test Two")

	h.do("", http.MethodGet, "/me/progress", "", http.StatusForbidden, nil)
	// A spoken position is a part of the book and an offset within it.
	var p apigen.Progress
	h.do(one, http.MethodPut, "/me/progress/book/book-1",
		`{"trackId":"part-2","positionMs":42000,"playbackRate":1.5,"updatedAt":"2026-01-01T10:00:00Z"}`, http.StatusOK, &p)
	if p.TrackId != "part-2" || p.PositionMs != 42000 || p.PlaybackRate != 1.5 || p.FinishedAt != nil {
		t.Fatalf("saved = %+v", p)
	}
	// An older save from another device does not win.
	h.do(one, http.MethodPut, "/me/progress/book/book-1",
		`{"trackId":"part-1","positionMs":5,"updatedAt":"2026-01-01T09:00:00Z"}`, http.StatusOK, &p)
	if p.TrackId != "part-2" || p.PositionMs != 42000 {
		t.Fatalf("older save won: %+v", p)
	}
	h.do(one, http.MethodPut, "/me/progress/book/book-1", `{"trackId":"track-1","positionMs":1}`, http.StatusNotFound, nil)
	h.do(one, http.MethodPut, "/me/progress/book/book-1", `{"positionMs":1}`, http.StatusBadRequest, nil)
	h.do(one, http.MethodPut, "/me/progress/book/book-1", `{"trackId":"part-1","positionMs":1,"playbackRate":9}`, http.StatusBadRequest, nil)
	h.do(one, http.MethodPut, "/me/progress/track/track-1", `{"positionMs":3000,"durationMs":60000}`, http.StatusOK, &p)
	h.do(one, http.MethodPut, "/me/progress/track/track-1", `{"trackId":"track-2","positionMs":3000}`, http.StatusBadRequest, nil)

	var list apigen.ProgressList
	h.do(one, http.MethodGet, "/me/progress", "", http.StatusOK, &list)
	if len(list.Items) != 2 || list.Items[0].Id != "track-1" || list.Items[1].Book == nil || list.Items[1].Book.Title != "Test Book" ||
		list.Items[1].Track == nil || list.Items[1].Track.Id != "part-2" {
		t.Fatalf("continue list = %+v", list.Items)
	}
	// Finished and hidden items leave the continue list but stay in all.
	h.do(one, http.MethodPut, "/me/progress/track/track-1", `{"positionMs":60000,"finished":true}`, http.StatusOK, &p)
	if p.FinishedAt == nil {
		t.Fatalf("finished = %+v", p)
	}
	h.do(one, http.MethodPut, "/me/progress/book/book-1", `{"trackId":"part-2","positionMs":42000,"hidden":true}`, http.StatusOK, nil)
	var continuing, all apigen.ProgressList
	h.do(one, http.MethodGet, "/me/progress?state=continue", "", http.StatusOK, &continuing)
	h.do(one, http.MethodGet, "/me/progress?state=all&limit=10", "", http.StatusOK, &all)
	if len(continuing.Items) != 0 || len(all.Items) != 2 {
		t.Fatalf("continue = %+v, all = %+v", continuing.Items, all.Items)
	}
	h.do(one, http.MethodGet, "/me/progress?limit=0", "", http.StatusBadRequest, nil)
	h.do(two, http.MethodGet, "/me/progress/book/book-1", "", http.StatusNotFound, nil)
	h.do(one, http.MethodGet, "/me/progress/book/book-1", "", http.StatusOK, &p)
	h.do(one, http.MethodDelete, "/me/progress/book/book-1", "", http.StatusNoContent, nil)
	h.do(one, http.MethodGet, "/me/progress/book/book-1", "", http.StatusNotFound, nil)

	// Recents keep the latest play per item, newest first.
	h.do(one, http.MethodPut, "/me/recents/album/album-1", `{"playedAt":"2026-01-01T10:00:00Z"}`, http.StatusNoContent, nil)
	h.do(one, http.MethodPut, "/me/recents/book/book-1", `{"playedAt":"2026-01-01T11:00:00Z"}`, http.StatusNoContent, nil)
	h.do(one, http.MethodPut, "/me/recents/album/album-1", "", http.StatusNoContent, nil)
	h.do(one, http.MethodPut, "/me/recents/album/missing", "", http.StatusNotFound, nil)
	var recents apigen.RecentList
	h.do(one, http.MethodGet, "/me/recents", "", http.StatusOK, &recents)
	if len(recents.Items) != 2 || recents.Items[0].Id != "album-1" || recents.Items[0].Album == nil ||
		recents.Items[1].Book == nil || time.Since(recents.Items[0].PlayedAt) > time.Minute {
		t.Fatalf("recents = %+v", recents.Items)
	}
	h.do(two, http.MethodGet, "/me/recents", "", http.StatusOK, &recents)
	if len(recents.Items) != 0 {
		t.Fatalf("second profile recents = %+v", recents.Items)
	}
}
