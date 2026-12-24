package app

import (
	"net/http"
	"net/http/httptest"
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

func TestStoryFolderAndIndependentProgressThroughTheGeneratedRouter(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	for _, query := range []string{
		`INSERT INTO library_books VALUES ('book-2', 'root-1', 'file:b/Part 10.m4b')`,
		`INSERT INTO library_tracks (id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns,
		  scan_generation, title, collection, book_id, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters)
		  VALUES ('part-10', 'root-1', 'b/Part 10.m4b', 1, 1, 1, 0, 'Part 10', 'Part 10', 'book-2', 1000, 'aac', 0, '{}', '{}', '[]')`,
	} {
		if _, err := h.db.ExecContext(t.Context(), query); err != nil {
			t.Fatal(err)
		}
	}
	h.addMember("Listener")
	token, _ := h.pair("Listener")
	var page apigen.LibraryBookPage
	h.do(token, http.MethodGet, "/library/books?limit=1", "", http.StatusOK, &page)
	if len(page.Items) != 1 || page.Items[0].Folder == nil || page.Items[0].Folder.Name != "b" || page.NextOffset == nil {
		t.Fatalf("paged book folder reference: %+v", page)
	}
	var folder apigen.LibraryStoryFolderDetail
	h.do(token, http.MethodGet, "/library/story-folders/root-1?folder=b", "", http.StatusOK, &folder)
	if folder.Folder.Name != "b" || len(folder.Stories) != 2 || folder.Stories[0].Book.Id != "book-1" ||
		folder.Stories[1].Book.Id != "book-2" || folder.Stories[1].Parts[0].MediaUrl == "" {
		t.Fatalf("story folder: %+v", folder)
	}
	var audio apigen.LibraryMusicPage
	h.do(token, http.MethodGet, "/library/music?kind=spoken&after=part-1&limit=1", "", http.StatusOK, &audio)
	if len(audio.Items) != 1 || audio.Items[0].Track.Id != "part-10" ||
		audio.Items[0].FolderStoryIndex == nil || *audio.Items[0].FolderStoryIndex != 1 {
		t.Fatalf("ordered spoken folder page: %+v", audio)
	}
	h.do(token, http.MethodGet, "/library/story-folders/root-1?folder=.", "", http.StatusNotFound, nil)
	h.do(token, http.MethodPut, "/me/progress/book/book-1", `{"trackId":"part-2","positionMs":42}`, http.StatusOK, nil)
	h.do(token, http.MethodPut, "/me/progress/book/book-2", `{"trackId":"part-10","positionMs":99,"finished":true}`, http.StatusOK, nil)
	var positions apigen.ProgressList
	h.do(token, http.MethodGet, "/me/progress?state=all&bookIds=missing&bookIds=book-2", "", http.StatusOK, &positions)
	if len(positions.Items) != 1 || positions.Items[0].Id != "book-2" ||
		positions.Items[0].PositionMs != 99 || positions.Items[0].FinishedAt == nil || positions.Items[0].Book != nil {
		t.Fatalf("filtered positions: %+v", positions)
	}
	h.do(token, http.MethodGet, "/me/progress", "", http.StatusOK, &positions)
	if len(positions.Items) != 1 || positions.Items[0].Book == nil || positions.Items[0].Book.Folder == nil {
		t.Fatalf("continue listening folder: %+v", positions)
	}
}

func TestSavedQueuePreservesExplicitPlaybackMode(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	h.addMember("Listener")
	phone, _ := h.pair("Listener")
	tablet, _ := h.pair("Listener")
	const path = "/me/queue"
	h.do(phone, http.MethodPut, path, `{"trackIds":["part-1","track-1"],"index":0,"positionMs":42,"playbackRate":1,"repeatMode":"off","mode":"standard"}`, http.StatusNoContent, nil)
	h.do(phone, http.MethodPut, path, `{"trackIds":["part-1","track-1"],"index":0,"positionMs":42,"playbackRate":1,"repeatMode":"off","mode":"spoken"}`, http.StatusNotFound, nil)
	var queue apigen.PlaybackQueue
	h.do(tablet, http.MethodGet, path, "", http.StatusOK, &queue)
	if queue.Snapshot.Mode == nil || *queue.Snapshot.Mode != apigen.QueueSnapshotModeStandard ||
		queue.Snapshot.BookId != nil || len(queue.Tracks) != 2 || queue.Tracks[0].BookId == nil {
		t.Fatalf("mixed playlist handoff: %+v", queue)
	}
}

func TestAppsCanKeepLibraryListsButNothingPersonal(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	h.addMember("Listener")
	token, _ := h.pair("Listener")
	get := func(path, tag string) *httptest.ResponseRecorder {
		t.Helper()
		w := httptest.NewRecorder()
		r := httptest.NewRequestWithContext(t.Context(), http.MethodGet, APIBase+path, nil)
		r.Header.Set("Authorization", "Bearer "+token)
		if tag != "" {
			r.Header.Set("If-None-Match", tag)
		}
		h.app.LAN.ServeHTTP(w, r)
		return w
	}
	for _, path := range []string{"/library/albums", "/library/books", "/library/artists", "/library/music", "/library/music?kind=spoken", "/library/books/book-1"} {
		first := get(path, "")
		tag := first.Header().Get("ETag")
		if first.Code != http.StatusOK || tag == "" || first.Header().Get("Cache-Control") != "private, no-cache" {
			t.Fatalf("%s: status %d, headers %v", path, first.Code, first.Header())
		}
		if again := get(path, tag); again.Code != http.StatusNotModified || again.Body.Len() != 0 {
			t.Fatalf("%s: status %d for a known list", path, again.Code)
		}
	}
	tag := get("/library/music", "").Header().Get("ETag")
	if _, err := h.db.ExecContext(t.Context(), `UPDATE library_tracks SET title = 'Retagged' WHERE id = 'track-1'`); err != nil {
		t.Fatal(err)
	}
	if changed := get("/library/music", tag); changed.Code != http.StatusOK || changed.Header().Get("ETag") == tag {
		t.Fatalf("status %d after a change", changed.Code)
	}
	for _, path := range []string{"/library/search?q=one", "/library/artists/none/tracks?q=one", "/me", "/me/recents", "/me/progress", "/me/favorites"} {
		if private := get(path, ""); private.Header().Get("ETag") != "" || private.Header().Get("Cache-Control") != "private, no-store" {
			t.Fatalf("%s can be kept: %v", path, private.Header())
		}
	}
}
