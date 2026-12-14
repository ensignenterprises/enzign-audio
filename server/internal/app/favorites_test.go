package app

import (
	"net/http"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestFavoritesBelongToEachProfile(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	h.addMember("Test One")
	h.addMember("Test Two")
	one, _ := h.pair("Test One")
	two, _ := h.pair("Test Two")

	h.do("", http.MethodGet, "/me/favorites", "", http.StatusForbidden, nil)
	h.do(one, http.MethodPut, "/me/favorites/album/album-1", "", http.StatusNoContent, nil)
	h.do(one, http.MethodPut, "/me/favorites/album/album-1", "", http.StatusNoContent, nil)
	h.do(one, http.MethodPut, "/me/favorites/track/track-2", "", http.StatusNoContent, nil)
	h.do(one, http.MethodPut, "/me/favorites/book/book-1", "", http.StatusNoContent, nil)
	h.do(one, http.MethodPut, "/me/favorites/book/album-1", "", http.StatusNotFound, nil)
	h.do(one, http.MethodPut, "/me/favorites/track/missing", "", http.StatusNotFound, nil)
	h.do(one, http.MethodPut, "/me/favorites/artist/x", "", http.StatusNotFound, nil)
	h.do(one, http.MethodDelete, "/me/favorites/artist/x", "", http.StatusNoContent, nil)

	var list apigen.FavoriteList
	h.do(one, http.MethodGet, "/me/favorites", "", http.StatusOK, &list)
	if len(list.Items) != 3 {
		t.Fatalf("favorites = %+v", list.Items)
	}
	for _, f := range list.Items {
		switch f.Kind {
		case apigen.FavoriteKindAlbum:
			if f.Album == nil || f.Album.Title != "Test Album" || f.Album.TrackCount != 2 {
				t.Errorf("album favorite = %+v", f.Album)
			}
		case apigen.FavoriteKindBook:
			if f.Book == nil || f.Book.Title != "Test Book" {
				t.Errorf("book favorite = %+v", f.Book)
			}
		case apigen.FavoriteKindTrack:
			if f.Track == nil || f.Track.Title != "Test Song Two" || f.Track.MediaUrl != APIBase+"/media/tracks/track-2" ||
				f.Track.AlbumId == nil || *f.Track.AlbumId != "album-1" || f.Track.Collection == nil || *f.Track.Collection != "Test Album" {
				t.Errorf("track favorite = %+v", f.Track)
			}
		}
	}

	h.do(two, http.MethodGet, "/me/favorites", "", http.StatusOK, &list)
	if len(list.Items) != 0 {
		t.Fatalf("second profile sees %+v", list.Items)
	}

	// A favorite whose item left the library stays, without details.
	if _, err := h.db.ExecContext(t.Context(), `DELETE FROM library_tracks WHERE id = 'track-2'`); err != nil {
		t.Fatal(err)
	}
	var after apigen.FavoriteList // fresh, so no field survives from an earlier decode
	h.do(one, http.MethodGet, "/me/favorites", "", http.StatusOK, &after)
	for _, f := range after.Items {
		if f.Id == "track-2" && f.Track != nil {
			t.Fatalf("missing track still described: %+v", f.Track)
		}
	}
	h.do(one, http.MethodDelete, "/me/favorites/track/track-2", "", http.StatusNoContent, nil)
	h.do(one, http.MethodDelete, "/me/favorites/track/track-2", "", http.StatusNoContent, nil)
	h.do(one, http.MethodGet, "/me/favorites", "", http.StatusOK, &list)
	if len(list.Items) != 2 {
		t.Fatalf("after remove = %+v", list.Items)
	}
}
