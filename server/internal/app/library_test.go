package app

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestLibraryScanAndBrowseSyntheticFixtures(t *testing.T) {
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is unavailable")
	}
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	fixtures := t.TempDir()
	generate := exec.CommandContext(t.Context(), "go", "run", ".", "-out", fixtures)
	generate.Dir = "../../../tests/fixtures"
	if data, err := generate.CombinedOutput(); err != nil {
		t.Fatalf("generate fixtures: %v\n%s", err, data)
	}

	music := filepath.Join(fixtures, "Music")
	spoken := filepath.Join(fixtures, "Spoken")
	for _, move := range []struct{ from, to string }{
		{"tagged.mp3", filepath.Join(music, "Original", "one.mp3")},
		{"tagged.flac", filepath.Join(music, "Second folder", "two.flac")},
		{"untagged.wav", filepath.Join(music, "A Different Album", "unknown.wav")},
		{"truncated.m4a", filepath.Join(music, "broken.m4a")},
		{"chapters.m4b", filepath.Join(spoken, "story.m4b")},
	} {
		if err := os.MkdirAll(filepath.Dir(move.to), 0o750); err != nil {
			t.Fatal(err)
		}
		if err := os.Rename(filepath.Join(fixtures, move.from), move.to); err != nil {
			t.Fatal(err)
		}
	}
	cfg, err := config.Load([]string{"-library", "music=" + music, "-library", "spoken=" + spoken, "-ffprobe", ffprobe}, func(string) string { return "" })
	if err != nil {
		t.Fatal(err)
	}
	database, err := db.Open(filepath.Join(t.TempDir(), "library.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	var logs bytes.Buffer
	application, err := New(t.Context(), cfg, slog.New(slog.NewTextHandler(&logs, nil)), database)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })

	var accepted apigen.LibraryScan
	headers := libraryRequest(t, application, http.MethodPost, APIBase+"/library/scans", http.StatusAccepted, &accepted, fixtures)
	location := headers.Get("Location")
	if accepted.State != apigen.Running || accepted.Id == "" || location != APIBase+"/library/scans/"+accepted.Id {
		t.Fatalf("accepted = %+v, location = %q", accepted, location)
	}
	finished := waitLibraryScan(t, application, location, fixtures)
	if finished.State != apigen.Completed || finished.Added+finished.Unchanged != 4 || finished.Skipped != 1 {
		t.Fatalf("finished = %+v", finished)
	}

	var full apigen.LibraryScan
	headers = libraryRequest(t, application, http.MethodPost, APIBase+"/library/scans?full=true", http.StatusAccepted, &full, fixtures)
	full = waitLibraryScan(t, application, headers.Get("Location"), fixtures)
	if full.State != apigen.Completed || full.Updated != 4 || full.Unchanged != 0 || full.Discovered == nil || *full.Discovered != 5 {
		t.Fatalf("full scan = %+v", full)
	}

	var albums apigen.LibraryAlbumPage
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/albums?limit=1", http.StatusOK, &albums, fixtures)
	if len(albums.Items) != 1 || albums.Items[0].Title != "A Different Album" || albums.NextOffset == nil || *albums.NextOffset != 1 {
		t.Fatalf("first album page = %+v", albums)
	}
	albums = apigen.LibraryAlbumPage{}
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/albums?limit=1&offset=1", http.StatusOK, &albums, fixtures)
	if len(albums.Items) != 1 || albums.Items[0].Title != "Fixture Album" || albums.NextOffset != nil {
		t.Fatalf("second album page = %+v", albums)
	}
	var album apigen.LibraryAlbumDetail
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/albums/"+albums.Items[0].Id, http.StatusOK, &album, fixtures)
	if len(album.Tracks) != 2 || !album.Album.HasCover || album.Tracks[0].Id == "" || album.Tracks[0].Chapters == nil ||
		album.Tracks[0].Title != "Échos de 東京" || album.Tracks[0].TrackNumber == nil || *album.Tracks[0].TrackNumber != 3 {
		t.Fatalf("album = %+v", album)
	}
	var artists apigen.LibraryArtistPage
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/artists", http.StatusOK, &artists, fixtures)
	if len(artists.Items) != 2 || artists.Items[0].Name != "Fixture Artist" || artists.Items[1].Name != "Fixture Ensemble" {
		t.Fatalf("artists = %+v", artists)
	}
	var books apigen.LibraryBookPage
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/books", http.StatusOK, &books, fixtures)
	if len(books.Items) != 1 || books.Items[0].Title != "Synthetic Story" {
		t.Fatalf("books = %+v", books)
	}
	var book apigen.LibraryBookDetail
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/books/"+books.Items[0].Id, http.StatusOK, &book, fixtures)
	if len(book.Parts) != 1 || len(book.Parts[0].Chapters) != 2 || book.Parts[0].Chapters[1].Title != "夜明け" || book.Parts[0].Chapters[1].StartMs != 1500 {
		t.Fatalf("book = %+v", book)
	}
	for query, wantCount := range map[string]int{"echos albu": 2, "fixture ensemble": 2, "東京": 2, "narr": 1, "synthetic": 1, `no" OR echos`: 0} {
		var matches apigen.LibrarySearchPage
		libraryRequest(t, application, http.MethodGet, APIBase+"/library/search?q="+url.QueryEscape(query), http.StatusOK, &matches, fixtures)
		if matches.Items == nil || len(matches.Items) != wantCount {
			t.Fatalf("search %q = %+v, want %d hits", query, matches, wantCount)
		}
		if wantCount == 2 && (matches.Items[0].AlbumId == nil || *matches.Items[0].AlbumId != album.Album.Id) {
			t.Fatalf("search %q album ID does not match: %+v", query, matches.Items[0])
		}
	}
	// Recreate the music root at the same path to exercise root-change
	// acceptance through the generated HTTP router.
	if err := os.Rename(music, music+"-previous"); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(music, 0o750); err != nil {
		t.Fatal(err)
	}
	headers = libraryRequest(t, application, http.MethodPost, APIBase+"/library/scans", http.StatusAccepted, &accepted, fixtures)
	rejected := waitLibraryScan(t, application, headers.Get("Location"), fixtures)
	if rejected.State != apigen.Failed || rejected.UnavailableRoots == nil || *rejected.UnavailableRoots != 1 || rejected.Removed != 0 {
		t.Fatalf("refused root replacement = %+v", rejected)
	}
	headers = libraryRequest(t, application, http.MethodPost, APIBase+"/library/scans?acceptRootChanges=true", http.StatusAccepted, &accepted, fixtures)
	replaced := waitLibraryScan(t, application, headers.Get("Location"), fixtures)
	if replaced.State != apigen.Completed || replaced.Removed != 3 || replaced.Unchanged != 1 {
		t.Fatalf("accepted root replacement = %+v", replaced)
	}
	if err := application.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	for _, secret := range []string{fixtures, "Échos de 東京", "Synthetic Story"} {
		if strings.Contains(logs.String(), secret) {
			t.Fatalf("info logs exposed %q", secret)
		}
	}
}

func TestLibraryProblemResponses(t *testing.T) {
	srv, database := newServer(t)
	for _, tc := range []struct {
		path string
		code int
	}{
		{"/library/albums?limit=0", http.StatusBadRequest},
		{"/library/artists?limit=101", http.StatusBadRequest},
		{"/library/books?offset=-1", http.StatusBadRequest},
		{"/library/search", http.StatusBadRequest},
		{"/library/search?q=%22", http.StatusBadRequest},
		{"/library/search?q=" + strings.Repeat("a", 201), http.StatusBadRequest},
		{"/library/albums/unknown", http.StatusNotFound},
		{"/library/books/unknown", http.StatusNotFound},
		{"/library/scans/unknown", http.StatusNotFound},
	} {
		var problem apigen.Problem
		status, header := getJSON(t, srv.URL+APIBase+tc.path, &problem)
		if status != tc.code || problem.Status != status || problem.Title == "" || header.Get("Content-Type") != "application/problem+json" {
			t.Fatalf("%s: status %d, headers %v, body %+v", tc.path, status, header, problem)
		}
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	var problem apigen.Problem
	status, header := getJSON(t, srv.URL+APIBase+"/library/albums", &problem)
	if status != http.StatusInternalServerError || problem.Status != status || header.Get("Content-Type") != "application/problem+json" {
		t.Fatalf("closed database: status %d, headers %v, body %+v", status, header, problem)
	}
}

func libraryRequest(t *testing.T, handler http.Handler, method, path string, status int, into any, privatePath string) http.Header {
	t.Helper()
	w := httptest.NewRecorder()
	handler.ServeHTTP(w, httptest.NewRequestWithContext(t.Context(), method, path, nil))
	if w.Code != status {
		t.Fatalf("%s %s: got %d, want %d, body %s", method, path, w.Code, status, w.Body)
	}
	if strings.Contains(w.Body.String(), privatePath) {
		t.Fatalf("%s exposed the library root", path)
	}
	if err := json.Unmarshal(w.Body.Bytes(), into); err != nil {
		t.Fatalf("%s: %v", path, err)
	}
	return w.Header()
}

func waitLibraryScan(t *testing.T, handler http.Handler, location, privatePath string) apigen.LibraryScan {
	t.Helper()
	timeout := time.NewTimer(10 * time.Second)
	defer timeout.Stop()
	ticker := time.NewTicker(10 * time.Millisecond)
	defer ticker.Stop()
	for {
		var scan apigen.LibraryScan
		libraryRequest(t, handler, http.MethodGet, location, http.StatusOK, &scan, privatePath)
		if scan.State != apigen.Running {
			return scan
		}
		select {
		case <-timeout.C:
			t.Fatal("library scan did not finish")
		case <-ticker.C:
		}
	}
}
