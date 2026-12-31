package app

import (
	"bytes"
	"log/slog"
	"net/http"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestPreparedALACRanges(t *testing.T) { checkCachedRanges(t, "alac", ".m4a", true) }

func TestLiveWMACachesOnlyCompletedAudio(t *testing.T) { checkCachedRanges(t, "wmav2", ".wma", false) }

// A device that failed to play such a file asks for its conversion.
func TestLiveFLACIsCachedToo(t *testing.T) { checkCachedRanges(t, "flac", ".flac", false) }

func checkCachedRanges(t *testing.T, codec, ext string, prepare bool) {
	t.Helper()
	ffmpeg, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is unavailable")
	}
	root := t.TempDir()
	filename := filepath.Join(root, "lossless"+ext)
	cmd := exec.CommandContext(t.Context(), ffmpeg, "-v", "error", "-f", "lavfi", "-i",
		"sine=duration=0.1", "-c:a", codec, filename)
	if data, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("generate synthetic audio: %v\n%s", err, data)
	}
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.FFmpeg, cfg.FFprobe = ffmpeg, ffprobe
	cfg.LibraryRoots = []config.LibraryRoot{{Path: root, Kind: config.Music}}
	database, err := db.Open(filepath.Join(t.TempDir(), "library.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })

	var scan apigen.LibraryScan
	headers := libraryRequest(t, application, http.MethodPost, APIBase+"/library/scans", http.StatusAccepted, &scan, root)
	waitLibraryScan(t, application, headers.Get("Location"), root)
	var hits apigen.LibrarySearchPage
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/search?q=lossless", http.StatusOK, &hits, root)
	if len(hits.Items) != 1 {
		t.Fatalf("got %d track search results", len(hits.Items))
	}
	mediaURL := hits.Items[0].MediaUrl
	url := mediaURL + "?formats=mp4:aac"
	if prepare {
		mediaRequest(t, application, http.MethodPost, APIBase+"/library/prewarm/"+hits.Items[0].Id, nil, http.StatusAccepted)
	} else {
		live := mediaRequest(t, application, http.MethodGet, url, nil, http.StatusOK)
		if live.Header().Get("ETag") != "" || !live.Flushed {
			t.Fatal("cold request did not stream live")
		}
	}
	deadline := time.Now().Add(15 * time.Second)
	for mediaRequest(t, application, http.MethodHead, url, nil, http.StatusOK).Header().Get("ETag") == "" {
		if time.Now().After(deadline) {
			t.Fatal("prewarm failed")
		}
		time.Sleep(25 * time.Millisecond)
	}
	full := mediaRequest(t, application, http.MethodGet, url, nil, http.StatusOK)
	etag := full.Header().Get("ETag")
	partial := mediaRequest(t, application, http.MethodGet, url, map[string]string{"Range": "bytes=2-5", "If-Range": etag}, http.StatusPartialContent)
	if !bytes.Contains(full.Body.Bytes(), []byte("moof")) || !bytes.Equal(partial.Body.Bytes(), full.Body.Bytes()[2:6]) {
		t.Fatal("incorrect AAC range")
	}
	mediaRequest(t, application, http.MethodGet, url, map[string]string{"If-None-Match": etag}, http.StatusNotModified)
	if err := os.WriteFile(filename, []byte("changed"), 0600); err != nil {
		t.Fatal(err)
	}
	mediaRequest(t, application, http.MethodGet, url, nil, http.StatusConflict)
}
