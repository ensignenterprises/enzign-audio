package app

import (
	"bytes"
	"context"
	"log/slog"
	"net/http"
	"net/netip"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Android can't play ALAC or WMA, so it always gets one of the server's conversions.
func TestHighQualityOfConvertedTracks(t *testing.T) {
	for _, tool := range []string{"ffmpeg", "ffprobe"} {
		if _, err := exec.LookPath(tool); err != nil {
			t.Skipf("%s is unavailable", tool)
		}
	}
	root := t.TempDir()
	for name, codec := range map[string]string{"lossless.m4a": "alac", "first.wma": "wmav2", "second.wma": "wmav2"} {
		noise := "anoisesrc=color=white:seed=1:duration=2:amplitude=0.3:sample_rate=48000"
		command := exec.CommandContext(t.Context(), "ffmpeg", "-v", "error", "-f", "lavfi", "-i", noise, "-ac", "2", "-c:a", codec, filepath.Join(root, name))
		if data, err := command.CombinedOutput(); err != nil {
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
	app, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = app.Close(context.WithoutCancel(t.Context())) })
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
	ask := func(title, query string) {
		mediaRequest(t, app, http.MethodPost, APIBase+"/library/prewarm/"+find(title).Id+query, nil, http.StatusAccepted)
	}
	// Waits for a copy whose tag starts with prefix.
	prepared := func(title, prefix string) (url, tag string, body []byte) {
		url = find(title).MediaUrl + "?formats=mp4:aac&quality=high"
		deadline := time.Now().Add(20 * time.Second)
		for {
			head := mediaRequest(t, app, http.MethodHead, url, nil, http.StatusOK)
			if tag = head.Header().Get("ETag"); tag != "" && strings.HasPrefix(tag, prefix) {
				return url, tag, mediaRequest(t, app, http.MethodGet, url, nil, http.StatusOK).Body.Bytes()
			}
			if time.Now().After(deadline) {
				t.Fatalf("no copy of %s was made", title)
			}
			time.Sleep(25 * time.Millisecond)
		}
	}

	// A player asks for two at once. They are not worth a high-quality copy,
	// but still need a conversion that seeks.
	ask("first", "?quality=high")
	ask("second", "?quality=high")
	for _, title := range []string{"first", "second"} {
		if _, tag, _ := prepared(title, `"`); strings.HasPrefix(tag, `"high-`) {
			t.Fatalf("made a high-quality copy of a lossy track: %s", tag)
		}
	}

	ask("lossless", "")
	url, first, playing := prepared("lossless", `"`)
	if strings.HasPrefix(first, `"high-`) {
		t.Fatalf("the temporary copy has tag %s", first)
	}
	ask("lossless", "?quality=high")
	_, better, _ := prepared("lossless", `"high-`)
	rest := mediaRequest(t, app, http.MethodGet, url, map[string]string{"Range": "bytes=100-199", "If-Range": first}, http.StatusPartialContent)
	if !bytes.Equal(rest.Body.Bytes(), playing[100:200]) || rest.Header().Get("ETag") != first {
		t.Fatal("the song changed to the better copy while it played")
	}
	mediaRequest(t, app, http.MethodHead, url, map[string]string{"If-None-Match": first}, http.StatusNotModified)
	if again := mediaRequest(t, app, http.MethodHead, url, nil, http.StatusOK); again.Header().Get("ETag") != better {
		t.Fatalf("the next play got %v", again.Header())
	}
}
