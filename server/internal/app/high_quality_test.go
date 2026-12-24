package app

import (
	"bytes"
	"context"
	"log/slog"
	"net/http"
	"net/netip"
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

func TestHighQualityCopies(t *testing.T) {
	for _, tool := range []string{"ffmpeg", "ffprobe"} {
		if _, err := exec.LookPath(tool); err != nil {
			t.Skipf("%s is unavailable", tool)
		}
	}
	root := t.TempDir()
	for _, args := range [][]string{
		{"-c:a", "flac", filepath.Join(root, "lossless.flac")},
		{"-c:a", "libmp3lame", "-b:a", "320k", filepath.Join(root, "lossy.mp3")},
	} {
		command := append([]string{"-v", "error", "-f", "lavfi", "-i", "anoisesrc=color=white:seed=1:duration=3:amplitude=0.3:sample_rate=96000", "-ac", "2"}, args...)
		if args[1] != "flac" {
			command = append(command[:len(command)-1], "-ar", "48000", command[len(command)-1])
		}
		if data, err := exec.CommandContext(t.Context(), "ffmpeg", command...).CombinedOutput(); err != nil {
			t.Fatalf("generate synthetic audio: %v\n%s", err, data)
		}
	}
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.LibraryRoots = []config.LibraryRoot{{Path: root, Kind: config.Music}}
	database, err := db.Open(filepath.Join(cfg.DataDir, "library.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	start := func() *App {
		application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{})
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = application.Close(context.WithoutCancel(t.Context())) })
		return application
	}
	app := start()
	var scan apigen.LibraryScan
	headers := libraryRequest(t, app, http.MethodPost, APIBase+"/library/scans", http.StatusAccepted, &scan, root)
	waitLibraryScan(t, app, headers.Get("Location"), root)
	find := func(title string) apigen.LibrarySearchHit {
		var hits apigen.LibrarySearchPage
		libraryRequest(t, app, http.MethodGet, APIBase+"/library/search?q="+title, http.StatusOK, &hits, root)
		if len(hits.Items) != 1 {
			t.Fatalf("got %d results for %s", len(hits.Items), title)
		}
		return hits.Items[0]
	}
	track, lossy := find("lossless"), find("lossy")
	url := track.MediaUrl + "?quality=high"

	// Nothing is ready, so the original plays without waiting.
	original := mediaRequest(t, app, http.MethodGet, url, nil, http.StatusOK)
	if original.Header().Get("Content-Type") != "audio/flac" {
		t.Fatalf("first play: %v", original.Header())
	}
	for _, hit := range []apigen.LibrarySearchHit{track, lossy} {
		mediaRequest(t, app, http.MethodPost, APIBase+"/library/prewarm/"+hit.Id+"?quality=high", nil, http.StatusAccepted)
	}
	deadline := time.Now().Add(20 * time.Second)
	for mediaRequest(t, app, http.MethodHead, url, nil, http.StatusOK).Header().Get("Content-Type") != "audio/mp4" {
		if time.Now().After(deadline) {
			t.Fatal("no copy was made")
		}
		time.Sleep(25 * time.Millisecond)
	}
	copied := mediaRequest(t, app, http.MethodGet, url, nil, http.StatusOK)
	tag, body := copied.Header().Get("ETag"), copied.Body.Bytes()
	if index, audio := bytes.Index(body, []byte("moov")), bytes.Index(body, []byte("mdat")); index < 0 || index > audio || bytes.Contains(body, []byte("moof")) {
		t.Fatal("the copy can't be searched from its start")
	}
	if len(body)*2 > original.Body.Len() || copied.Header().Get("Accept-Ranges") != "bytes" {
		t.Fatalf("copy has %d bytes and the original %d, headers %v", len(body), original.Body.Len(), copied.Header())
	}
	output := filepath.Join(t.TempDir(), "copy.m4a")
	if err := os.WriteFile(output, body, 0o600); err != nil {
		t.Fatal(err)
	}
	details, err := exec.CommandContext(t.Context(), "ffprobe", "-v", "error", "-show_entries", "stream=codec_name,sample_rate,channels", "-of", "csv=p=0", output).Output()
	if err != nil || strings.TrimSpace(string(details)) != "aac,48000,2" {
		t.Fatalf("copy is %q: %v", details, err)
	}
	part := mediaRequest(t, app, http.MethodGet, url, map[string]string{"Range": "bytes=100-199", "If-Range": tag}, http.StatusPartialContent)
	if !bytes.Equal(part.Body.Bytes(), body[100:200]) {
		t.Fatal("wrong range of the copy")
	}

	// A player that has the first bytes of the original gets the rest of it.
	first := original.Header().Get("ETag")
	rest := mediaRequest(t, app, http.MethodGet, url, map[string]string{"Range": "bytes=100-199", "If-Range": first}, http.StatusPartialContent)
	if !bytes.Equal(rest.Body.Bytes(), original.Body.Bytes()[100:200]) {
		t.Fatal("mixed the copy into the original")
	}
	mediaRequest(t, app, http.MethodHead, url, map[string]string{"If-None-Match": first}, http.StatusNotModified)
	// At home nothing asks for less than the original.
	if home := mediaRequest(t, app, http.MethodHead, track.MediaUrl, map[string]string{"If-None-Match": tag}, http.StatusOK); home.Header().Get("ETag") != first {
		t.Fatalf("home got %v", home.Header())
	}
	arrived := mediaRequest(t, app, http.MethodGet, track.MediaUrl, map[string]string{"Range": "bytes=100-199", "If-Range": tag}, http.StatusPartialContent)
	if !bytes.Equal(arrived.Body.Bytes(), body[100:200]) {
		t.Fatal("coming home in the middle of a song changed it")
	}
	if mp3 := mediaRequest(t, app, http.MethodHead, lossy.MediaUrl+"?quality=high", nil, http.StatusOK); mp3.Header().Get("Content-Type") != "audio/mpeg" {
		t.Fatalf("converted a lossy track: %v", mp3.Header())
	}

	if err := app.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	app = start()
	if again := mediaRequest(t, app, http.MethodHead, url, nil, http.StatusOK); again.Header().Get("ETag") != tag {
		t.Fatalf("the copy did not survive a restart: %v", again.Header())
	}
	copies, _ := filepath.Glob(filepath.Join(cfg.DataDir, "high-quality", "*"))
	if len(copies) != 1 {
		t.Fatalf("kept %v", copies)
	}
	if err := os.Remove(copies[0]); err != nil {
		t.Fatal(err)
	}
	// A phone that saved the copy can go on playing it.
	mediaRequest(t, app, http.MethodHead, url, map[string]string{"If-None-Match": tag}, http.StatusNotModified)
	mediaRequest(t, app, http.MethodGet, url, map[string]string{"Range": "bytes=100-199", "If-Range": tag}, http.StatusOK)
	if err := os.WriteFile(filepath.Join(root, "lossless.flac"), []byte("changed"), 0o600); err != nil {
		t.Fatal(err)
	}
	mediaRequest(t, app, http.MethodHead, url, map[string]string{"If-None-Match": tag}, http.StatusConflict)
}
