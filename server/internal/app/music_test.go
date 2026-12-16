package app

import (
	"net/http"
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestMemberMusicBrowser(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	if _, err := h.db.ExecContext(t.Context(), `UPDATE library_tracks SET normalized_tags='{"GainDB":-6.5}' WHERE id='track-1'`); err != nil {
		t.Fatal(err)
	}
	h.addMember("Listener")
	token, _ := h.pair("Listener")
	h.do(token, http.MethodGet, "/library/music?limit=101", "", http.StatusBadRequest, nil)
	var first, last apigen.LibraryMusicPage
	h.do(token, http.MethodGet, "/library/music?limit=1", "", http.StatusOK, &first)
	if len(first.Items) != 1 || first.NextAfter == nil || *first.NextAfter != "track-1" {
		t.Fatalf("first page: %+v", first)
	}
	song := first.Items[0]
	if song.Track.GainDb == nil || *song.Track.GainDb != -6.5 {
		t.Fatalf("music browser lost the track gain: %+v", song.Track)
	}
	if song.Track.Id != "track-1" || song.Track.MediaUrl == "" || song.RootId != "root-1" || !slices.Equal(song.Folders, []string{"a"}) {
		t.Fatalf("music entry: %+v", song)
	}
	// A rescan removing an earlier row must not shift the next page.
	if _, err := h.db.ExecContext(t.Context(), `DELETE FROM library_tracks WHERE id='track-1'`); err != nil {
		t.Fatal(err)
	}
	h.do(token, http.MethodGet, "/library/music?after="+*first.NextAfter, "", http.StatusOK, &last)
	if last.NextAfter != nil || len(last.Items) != 1 || last.Items[0].Track.Id != "track-2" || last.Items[0].Track.GainDb != nil {
		t.Fatalf("last page includes non-music or duplicates: %+v", last)
	}
}
