package embedded

import (
	"bytes"
	"encoding/json"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const phoneFormats = "mp3:mp3,mp4:aac,flac:flac,ogg:opus,wav:pcm_s16le"

// TestOnDeviceLibrary follows a person without a server: add a song and an
// audiobook, browse, play, keep a place, delete, and open the app again.
func TestOnDeviceLibrary(t *testing.T) {
	fixtures := syntheticAudio(t)
	t.Setenv("PATH", t.TempDir()) // A phone has no FFmpeg or FFprobe.
	home := t.TempDir()
	data := filepath.Join(home, "app")
	engine := open(t, data)
	c := connect(t, engine)

	c.get("api/v1/library/albums", http.StatusOK, nil)
	music, spoken := c.folders()
	song := c.add(music, filepath.Join(fixtures, "tagged.mp3"))
	c.add(spoken, filepath.Join(fixtures, "chapters.m4b"))

	var albums apigen.LibraryAlbumPage
	c.until("api/v1/library/albums", &albums, func() bool { return len(albums.Items) == 1 })
	if got := albums.Items[0]; got.Title != "Fixture Album" {
		t.Fatalf("album got %+v", got)
	}
	var album apigen.LibraryAlbumDetail
	c.get("api/v1/library/albums/"+albums.Items[0].Id, http.StatusOK, &album)
	track := album.Tracks[0]
	if track.Title != "Échos de 東京" || !track.HasCover {
		t.Fatalf("track got %+v", track)
	}
	if cover := c.get("api/v1/library/covers/album/"+albums.Items[0].Id, http.StatusOK, nil); !bytes.HasPrefix(cover, []byte("\xff\xd8")) {
		t.Fatal("the embedded cover was not served as JPEG")
	}
	var books apigen.LibraryBookPage
	c.until("api/v1/library/books", &books, func() bool { return len(books.Items) == 1 })
	var book apigen.LibraryBookDetail
	c.get("api/v1/library/books/"+books.Items[0].Id, http.StatusOK, &book)
	if len(book.Parts) != 1 || len(book.Parts[0].Chapters) != 2 || book.Parts[0].Chapters[1].Title != "夜明け" {
		t.Fatalf("book got %+v", book)
	}

	// The apps always get the original, whatever formats the request lists.
	part := c.do(http.MethodGet, "api/v1/media/tracks/"+track.Id+"?formats=mp4:aac", nil, http.Header{"Range": {"bytes=10-19"}}, http.StatusPartialContent, nil)
	if !bytes.Equal(part, song[10:20]) {
		t.Fatal("the audio range did not match the imported file")
	}
	c.get("api/v1/library/tracks/"+track.Id+"/waveform?startMs=0", http.StatusServiceUnavailable, nil)

	place := "api/v1/me/progress/book/" + books.Items[0].Id
	c.put(place, apigen.ProgressUpdate{TrackId: &book.Parts[0].Id, PositionMs: 1000})

	// iOS can move an app's storage on an update. Nothing may be lost.
	if err := engine.Close(); err != nil {
		t.Fatal(err)
	}
	moved := filepath.Join(home, "moved")
	if err := os.Rename(data, moved); err != nil {
		t.Fatal(err)
	}
	reopened := open(t, moved)
	if reopened.Credential() == engine.Credential() || reopened.Pin() != engine.Pin() {
		t.Fatal("a restart should rotate the credential and keep the pin")
	}
	again := connect(t, reopened)
	var saved apigen.Progress
	again.get(place, http.StatusOK, &saved)
	if saved.PositionMs != 1000 {
		t.Fatalf("saved place got %+v", saved)
	}
	again.get("api/v1/library/albums/"+albums.Items[0].Id, http.StatusOK, nil)
	again.get("api/v1/media/tracks/"+track.Id, http.StatusOK, nil)

	again.do(http.MethodDelete, "api/v1/library/tracks/"+track.Id, nil, nil, http.StatusNoContent, nil)
	again.do(http.MethodDelete, "api/v1/library/tracks/"+track.Id, nil, nil, http.StatusNotFound, nil)
	again.get("api/v1/library/albums/"+albums.Items[0].Id, http.StatusNotFound, nil)
	if left, err := filepath.Glob(filepath.Join(moved, "library", "Music", "[^.]*")); err != nil || len(left) != 0 {
		t.Fatalf("deleting left %v, %v", left, err)
	}
}

// Adding a folder again, or after the app was closed midway, sends the same files.
func TestAddingASongAgainKeepsOneCopy(t *testing.T) {
	fixtures := syntheticAudio(t)
	home := t.TempDir()
	c := connect(t, open(t, home))
	music, _ := c.folders()
	data := c.add(music, filepath.Join(fixtures, "tagged.mp3"))
	var songs apigen.LibraryMusicPage
	c.until("api/v1/library/music", &songs, func() bool { return len(songs.Items) == 1 })
	var again apigen.Upload
	if err := json.Unmarshal(c.upload(music, "renamed.mp3", data, http.StatusOK), &again); err != nil {
		t.Fatal(err)
	}
	if again.Existing == nil || !*again.Existing || path.Base(again.Path) != "tagged.mp3" {
		t.Fatalf("second copy got %+v", again)
	}
	other := append(bytes.Clone(data[:len(data)-1]), data[len(data)-1]^1)
	if err := json.Unmarshal(c.upload(music, "renamed.mp3", other, http.StatusOK), &again); err != nil {
		t.Fatal(err)
	}
	if *again.Existing || path.Base(again.Path) != "renamed.mp3" {
		t.Fatalf("a file that differs in one byte got %+v", again)
	}
}

func TestOnDeviceLibraryRefusesUnplayableFiles(t *testing.T) {
	fixtures := syntheticAudio(t)
	c := connect(t, open(t, t.TempDir()))
	music, _ := c.folders()
	data, err := os.ReadFile(filepath.Join(fixtures, "tagged.flac"))
	if err != nil {
		t.Fatal(err)
	}
	// An app that can't play FLAC.
	limited, err := Open(t.TempDir(), "mp3:mp3")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = limited.Close() })
	other := connect(t, limited)
	folder, _ := other.folders()
	var problem apigen.Problem
	if err := json.Unmarshal(other.upload(folder, "song.flac", data, http.StatusBadRequest), &problem); err != nil {
		t.Fatal(err)
	}
	if problem.Detail == nil || *problem.Detail != "This device can't play this kind of file, so it was not added" {
		t.Fatalf("problem got %+v", problem)
	}
	c.upload(music, "notes.mp3", bytes.Repeat([]byte("not audio "), 500), http.StatusBadRequest)
	c.upload(music, "song.flac", data, http.StatusOK)
}

// A song moved to Stories stays there, but not after it is deleted.
func TestOnDeviceSongMovedToStories(t *testing.T) {
	song := filepath.Join(syntheticAudio(t), "tagged.mp3")
	c := connect(t, open(t, t.TempDir()))
	music, _ := c.folders()
	c.add(music, song)
	var songs apigen.LibraryMusicPage
	c.until("api/v1/library/music", &songs, func() bool { return len(songs.Items) == 1 })
	id := songs.Items[0].Track.Id
	var moved apigen.LibraryPlacement
	c.do(http.MethodPut, "api/v1/library/placements/track/"+id, []byte(`{"kind":"spoken"}`),
		http.Header{"Content-Type": {"application/json"}}, http.StatusOK, &moved)
	c.get("api/v1/library/books/"+moved.ItemId, http.StatusOK, nil)

	c.do(http.MethodDelete, "api/v1/library/tracks/"+id, nil, nil, http.StatusNoContent, nil)
	c.get("api/v1/library/books/"+moved.ItemId, http.StatusNotFound, nil)
	c.add(music, song)
	var albums apigen.LibraryAlbumPage
	c.until("api/v1/library/albums", &albums, func() bool { return len(albums.Items) == 1 })
}

// Phone recorders and downloads label ordinary AAC with many MP4 brands.
func TestOnDeviceLibraryAcceptsAnyMP4Brand(t *testing.T) {
	data, err := os.ReadFile(filepath.Join(syntheticAudio(t), "tagged.m4a"))
	if err != nil {
		t.Fatal(err)
	}
	c := connect(t, open(t, t.TempDir()))
	music, _ := c.folders()
	for _, brand := range []string{"3gp4", "dash", "M4V "} {
		copy(data[8:12], brand)
		c.upload(music, brand[:3]+".m4a", data, http.StatusOK)
	}
	var songs apigen.LibraryMusicPage
	c.until("api/v1/library/music", &songs, func() bool { return len(songs.Items) == 3 })
	req, err := http.NewRequestWithContext(t.Context(), http.MethodHead, c.base+"api/v1/media/tracks/"+songs.Items[0].Track.Id, nil)
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Authorization", "Bearer "+c.credential)
	resp, err := c.http.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if got := resp.Header.Get("Content-Type"); got != "audio/mp4" {
		t.Fatalf("players get the type %q, want audio/mp4", got)
	}
}

// Suspending an app can kill its listening socket without telling it.
func TestRelistenRestoresTheConnection(t *testing.T) {
	engine := open(t, t.TempDir())
	c := connect(t, engine)
	for range 3 {
		if err := engine.Relisten(); err != nil {
			t.Fatal(err)
		}
		c.http.CloseIdleConnections()
		c.get("api/v1/me", http.StatusOK, nil)
	}
	if err := engine.Close(); err != nil {
		t.Fatal(err)
	}
	if engine.Relisten() == nil {
		t.Fatal("a closed library listened again")
	}
}

func TestOnlyTheAppCanConnect(t *testing.T) {
	c := connect(t, open(t, t.TempDir()))
	c.do(http.MethodPost, "api/v1/devices/pairings/redeem", nil, http.Header{"Authorization": nil}, http.StatusUnauthorized, nil)
	c.do(http.MethodGet, "api/v1/library/albums", nil, http.Header{"Authorization": nil}, http.StatusUnauthorized, nil)
	c.do(http.MethodGet, "api/v1/library/albums", nil, http.Header{"Authorization": {"Bearer wrong"}}, http.StatusUnauthorized, nil)
	c.do(http.MethodGet, "api/v1/library/albums", nil, http.Header{"Host": {"other.invalid"}}, http.StatusNotFound, nil)
}
