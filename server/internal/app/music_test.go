package app

import (
	"encoding/json"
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

func TestBulkPagesLoadAListInFewAnswersThatTheAppsCanSave(t *testing.T) {
	h := newHousehold(t)
	h.seedLibrary()
	// 1,050 more songs, and 50 more story parts with 1,000 chapters each.
	for _, query := range []string{
		`WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 1050)
		 INSERT INTO library_tracks (id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns, scan_generation, title,
		  collection, album_id, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters)
		 SELECT printf('song-%04d', i), 'root-1', printf('c/%04d.mp3', i), 1, 1, 1, 0, 'Song ' || i, 'Test Album', 'album-1',
		  1000, 'mp3', 0, '{}', '{}', '[]' FROM n`,
		`WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 50),
		 c(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM c WHERE i < 1000)
		 INSERT INTO library_tracks (id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns, scan_generation, title,
		  collection, book_id, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters)
		 SELECT printf('story-%04d', i), 'root-1', printf('b/s%04d.mp3', i), 1, 1, 1, 0, 'Story ' || i, 'Test Book', 'book-1',
		  1000000, 'aac', 0, '{}', '{}',
		  (SELECT json_group_array(json_object('title', 'A chapter with a name ' || i, 'startMs', i * 1000, 'endMs', i * 1000 + 999)) FROM c)
		 FROM n`,
	} {
		if _, err := h.db.ExecContext(t.Context(), query); err != nil {
			t.Fatal(err)
		}
	}
	h.addMember("Listener")
	token, _ := h.pair("Listener")
	for _, tc := range []struct {
		query        string
		items, pages int
	}{
		{"kind=music&bulk=true", 1052, 2},
		{"kind=music&bulk=true&limit=1", 1052, 2},
		{"kind=music&bulk=false&limit=100", 1052, 11},
		{"kind=spoken&bulk=true", 52, 3},
	} {
		ids, pages, after := []string{}, 0, ""
		for {
			var page apigen.LibraryMusicPage
			h.do(token, http.MethodGet, "/library/music?"+tc.query+"&after="+after, "", http.StatusOK, &page)
			pages++
			for _, song := range page.Items {
				if song.Track.MediaUrl == "" {
					t.Fatalf("%s: %s can't be played", tc.query, song.Track.Id)
				}
				ids = append(ids, song.Track.Id)
			}
			if body, err := json.Marshal(page); err != nil || len(body) > 4<<20 {
				t.Fatalf("%s: a page of %d bytes is too large for the apps to save, error %v", tc.query, len(body), err)
			}
			if page.NextAfter == nil {
				break
			}
			if *page.NextAfter <= after {
				t.Fatalf("%s: paging stopped at %q", tc.query, after)
			}
			after = *page.NextAfter
		}
		if len(ids) != tc.items || !slices.IsSorted(ids) || len(slices.Compact(ids)) != tc.items || pages != tc.pages {
			t.Errorf("%s: %d items in %d pages, want %d in %d", tc.query, len(ids), pages, tc.items, tc.pages)
		}
	}
	h.do(token, http.MethodGet, "/library/music?bulk=maybe", "", http.StatusBadRequest, nil)
}
