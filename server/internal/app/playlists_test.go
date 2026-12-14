package app

import (
	"encoding/json"
	"net/http"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func trackOrder(d apigen.PlaylistDetail) []string {
	ids := make([]string, len(d.Items))
	for i, it := range d.Items {
		ids[i] = it.TrackId
	}
	return ids
}

func TestPlaylistsLifecycle(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	h.addMember("Test One")
	h.addMember("Test Two")
	one, _ := h.pair("Test One")
	two, _ := h.pair("Test Two")

	h.do("", http.MethodGet, "/me/playlists", "", http.StatusForbidden, nil)
	h.do(one, http.MethodPost, "/me/playlists", `{"name":"  "}`, http.StatusBadRequest, nil)
	h.do(one, http.MethodPost, "/me/playlists", `{"name":"X","trackIds":["missing"]}`, http.StatusNotFound, nil)

	var d apigen.PlaylistDetail
	h.do(one, http.MethodPost, "/me/playlists", `{"name":"Test Mix","trackIds":["track-1","part-1"]}`, http.StatusCreated, &d)
	id := d.Playlist.Id
	if d.Playlist.ItemCount != 2 || d.Items[0].Track == nil || d.Items[0].Track.MediaUrl != APIBase+"/media/tracks/track-1" {
		t.Fatalf("created = %+v", d)
	}
	h.do(one, http.MethodPost, "/me/playlists/"+id+"/items", `{"trackIds":["track-2","track-1"],"position":1}`, http.StatusOK, &d)
	if got := trackOrder(d); len(got) != 4 || got[0] != "track-1" || got[1] != "track-2" || got[2] != "track-1" || got[3] != "part-1" {
		t.Fatalf("after insert = %v", got)
	}
	// Reverse the order by item ID; the duplicate track keeps its own entry.
	ids := []string{d.Items[3].Id, d.Items[2].Id, d.Items[1].Id, d.Items[0].Id}
	body, _ := json.Marshal(apigen.PlaylistOrder{ItemIds: ids})
	h.do(one, http.MethodPut, "/me/playlists/"+id+"/items", string(body), http.StatusOK, &d)
	if got := trackOrder(d); got[0] != "part-1" || got[3] != "track-1" || d.Items[0].Id != ids[0] {
		t.Fatalf("after reorder = %v", got)
	}
	h.do(one, http.MethodPut, "/me/playlists/"+id+"/items", `{"itemIds":["`+ids[0]+`"]}`, http.StatusConflict, nil)
	body, _ = json.Marshal(apigen.PlaylistOrder{ItemIds: []string{ids[0], ids[0], ids[1], ids[2]}})
	h.do(one, http.MethodPut, "/me/playlists/"+id+"/items", string(body), http.StatusConflict, nil)

	h.do(one, http.MethodDelete, "/me/playlists/"+id+"/items/"+ids[1], "", http.StatusOK, &d)
	if got := trackOrder(d); len(got) != 3 || got[0] != "part-1" || got[1] != "track-2" {
		t.Fatalf("after remove = %v", got)
	}
	h.do(one, http.MethodDelete, "/me/playlists/"+id+"/items/"+ids[1], "", http.StatusNotFound, nil)

	var renamed apigen.Playlist
	h.do(one, http.MethodPatch, "/me/playlists/"+id, `{"name":"Test Renamed"}`, http.StatusOK, &renamed)
	if renamed.Name != "Test Renamed" || renamed.ItemCount != 3 {
		t.Fatalf("renamed = %+v", renamed)
	}

	// Another profile can neither see nor change it.
	var list apigen.PlaylistList
	h.do(two, http.MethodGet, "/me/playlists", "", http.StatusOK, &list)
	if len(list.Items) != 0 {
		t.Fatalf("second profile lists %+v", list.Items)
	}
	h.do(two, http.MethodGet, "/me/playlists/"+id, "", http.StatusNotFound, nil)
	h.do(two, http.MethodPost, "/me/playlists/"+id+"/items", `{"trackIds":["track-1"]}`, http.StatusNotFound, nil)
	h.do(two, http.MethodDelete, "/me/playlists/"+id, "", http.StatusNotFound, nil)

	// A track that leaves the library keeps its place without details.
	if res, err := h.db.ExecContext(t.Context(), `DELETE FROM library_tracks WHERE id = 'track-2'`); err != nil {
		t.Fatal(err)
	} else if n, _ := res.RowsAffected(); n != 1 {
		t.Fatalf("deleted %d tracks", n)
	}
	var after apigen.PlaylistDetail // fresh, so no field survives from an earlier decode
	h.do(one, http.MethodGet, "/me/playlists/"+id, "", http.StatusOK, &after)
	if len(after.Items) != 3 || after.Items[1].TrackId != "track-2" || after.Items[1].Track != nil {
		t.Fatalf("missing track item = %+v", after.Items[1])
	}

	h.do(one, http.MethodDelete, "/me/playlists/"+id, "", http.StatusNoContent, nil)
	h.do(one, http.MethodGet, "/me/playlists", "", http.StatusOK, &list)
	if len(list.Items) != 0 {
		t.Fatalf("after delete = %+v", list.Items)
	}
}
