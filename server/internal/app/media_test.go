package app

import (
	"bytes"
	"encoding/json"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestPlaybackRejectsRequestBodies(t *testing.T) {
	srv, _ := newServer(t)
	for _, method := range []string{http.MethodGet, http.MethodHead} {
		for _, chunked := range []bool{false, true} {
			r := httptest.NewRequestWithContext(t.Context(), method, APIBase+"/media/tracks/missing", strings.NewReader("unexpected body"))
			if chunked {
				r.ContentLength = -1
				r.TransferEncoding = []string{"chunked"}
			}
			w := httptest.NewRecorder()
			srv.Config.Handler.ServeHTTP(w, r)
			if w.Code != http.StatusBadRequest || w.Header().Get("Connection") != "close" {
				t.Errorf("%s, chunked=%t returned %d and Connection %q, want 400 and close", method, chunked, w.Code, w.Header().Get("Connection"))
			}
			if method == http.MethodHead && w.Body.Len() != 0 {
				t.Error("HEAD wrote a problem body")
			}
		}
	}
}

func testDirectMedia(t *testing.T, handler http.Handler, track apigen.LibraryTrack, filename string) {
	t.Helper()
	original, err := os.ReadFile(filename)
	if err != nil {
		t.Fatal(err)
	}
	if track.MediaUrl != APIBase+"/media/tracks/"+track.Id {
		t.Fatalf("invalid media URL %q", track.MediaUrl)
	}
	mediaURL := track.MediaUrl
	contentType := "audio/mpeg"
	if track.Codec == "aac" {
		mediaURL += "?formats=mp4:aac"
		contentType = "audio/mp4"
	}
	full := mediaRequest(t, handler, http.MethodGet, mediaURL, nil, http.StatusOK)
	etag, modified := full.Header().Get("ETag"), full.Header().Get("Last-Modified")
	if !strings.HasPrefix(etag, `"`) || !strings.HasSuffix(etag, `"`) || modified == "" ||
		full.Header().Get("Content-Type") != contentType || full.Header().Get("Accept-Ranges") != "bytes" ||
		full.Header().Get("Content-Length") != strconv.Itoa(len(original)) || !bytes.Equal(full.Body.Bytes(), original) {
		t.Fatalf("unexpected original response headers: %v", full.Header())
	}

	for _, tc := range []struct {
		name, method string
		headers      map[string]string
		status       int
		body         []byte
		contentRange string
	}{
		{"closed range", http.MethodGet, map[string]string{"Range": "bytes=3-8"}, 206, original[3:9], fmt.Sprintf("bytes 3-8/%d", len(original))},
		{"suffix range", http.MethodGet, map[string]string{"Range": "bytes=-4"}, 206, original[len(original)-4:], fmt.Sprintf("bytes %d-%d/%d", len(original)-4, len(original)-1, len(original))},
		{"date If-Range", http.MethodGet, map[string]string{"Range": "bytes=-4", "If-Range": modified}, 200, original, ""},
		{"open range", http.MethodGet, map[string]string{"Range": "bytes=8-", "If-Range": etag}, 206, original[8:], fmt.Sprintf("bytes 8-%d/%d", len(original)-1, len(original))},
		{"stale If-Range", http.MethodGet, map[string]string{"Range": "bytes=3-8", "If-Range": `"old"`}, 200, original, ""},
		{"weak If-Range", http.MethodGet, map[string]string{"Range": "bytes=3-8", "If-Range": "W/" + etag}, 200, original, ""},
		{"multiple ranges", http.MethodGet, map[string]string{"Range": "bytes=3-8,10-12"}, 200, original, ""},
		{"unsatisfiable", http.MethodGet, map[string]string{"Range": fmt.Sprintf("bytes=%d-", len(original))}, 416, nil, fmt.Sprintf("bytes */%d", len(original))},
		{"zero suffix", http.MethodGet, map[string]string{"Range": "bytes=-0"}, 416, nil, fmt.Sprintf("bytes */%d", len(original))},
		{"zero suffix with plus sign", http.MethodGet, map[string]string{"Range": "bytes=-+0"}, 416, nil, fmt.Sprintf("bytes */%d", len(original))},
		{"zero suffix with stale If-Range", http.MethodGet, map[string]string{"Range": "bytes=-0", "If-Range": `"old"`}, 200, original, ""},
		{"zero suffix with matching If-None-Match", http.MethodGet, map[string]string{"Range": "bytes=-0", "If-None-Match": etag}, 304, nil, ""},
		{"malformed", http.MethodGet, map[string]string{"Range": "bytes=nonsense"}, 416, nil, ""},
		{"matching If-None-Match", http.MethodGet, map[string]string{"If-None-Match": `"older", W/` + etag, "Range": "bytes=3-8"}, 304, nil, ""},
		{"matching If-Modified-Since", http.MethodGet, map[string]string{"If-Modified-Since": modified}, 304, nil, ""},
		{"If-None-Match takes priority", http.MethodGet, map[string]string{"If-Modified-Since": modified, "If-None-Match": `"older"`}, 200, original, ""},
		{"failed If-Match", http.MethodGet, map[string]string{"If-Match": `"older"`}, 412, nil, ""},
		{"HEAD ignores Range", http.MethodHead, map[string]string{"Range": "bytes=3-8"}, 200, nil, ""},
		{"conditional HEAD", http.MethodHead, map[string]string{"If-None-Match": etag}, 304, nil, ""},
	} {
		t.Run(filepath.Ext(filename)+"/"+tc.name, func(t *testing.T) {
			w := mediaRequest(t, handler, tc.method, mediaURL, tc.headers, tc.status)
			if got := w.Header().Get("Content-Range"); got != tc.contentRange {
				t.Errorf("Content-Range = %q, want %q", got, tc.contentRange)
			}
			if tc.status >= 400 {
				assertMediaProblem(t, w, tc.status)
				return
			}
			if !bytes.Equal(w.Body.Bytes(), tc.body) || w.Header().Get("ETag") != etag {
				t.Errorf("wrong body or ETag for %s", tc.name)
			}
			if tc.method == http.MethodHead && tc.status == http.StatusOK &&
				(w.Header().Get("Content-Length") != strconv.Itoa(len(original)) ||
					w.Header().Get("Last-Modified") != modified || w.Header().Get("Content-Type") != contentType) {
				t.Errorf("HEAD headers = %v", w.Header())
			}
		})
	}
	for _, tc := range []struct {
		field, method, match string
		status               int
	}{
		{"If-Match", http.MethodGet, etag, http.StatusOK},
		{"If-Match", http.MethodHead, "W/" + etag, http.StatusPreconditionFailed},
		{"If-None-Match", http.MethodGet, "W/" + etag, http.StatusNotModified},
		{"If-None-Match", http.MethodHead, etag, http.StatusNotModified},
		{"If-Range", http.MethodGet, etag, http.StatusOK},
	} {
		t.Run(filepath.Ext(filename)+"/repeated "+tc.field+" "+tc.method, func(t *testing.T) {
			r := httptest.NewRequestWithContext(t.Context(), tc.method, mediaURL, nil)
			if tc.field == "If-Range" {
				r.Header.Set("Range", "bytes=3-8")
				r.Header.Add(tc.field, tc.match)
				r.Header.Add(tc.field, `"older"`)
			} else {
				r.Header.Add(tc.field, `"older"`)
				r.Header.Add(tc.field, tc.match)
			}
			w := httptest.NewRecorder()
			handler.ServeHTTP(w, r)
			if w.Code != tc.status {
				t.Fatalf("status = %d, want %d", w.Code, tc.status)
			}
		})
	}
}

func TestQuickTimeAACTranscodesForMP4Clients(t *testing.T) {
	ffmpeg, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is unavailable")
	}
	root := t.TempDir()
	filename := filepath.Join(root, "quicktime.m4a")
	// The MOV output has its moov at the end by default, so FFmpeg needs
	// to seek backwards to decode it.
	cmd := exec.CommandContext(t.Context(), ffmpeg, "-v", "error", "-f", "lavfi", "-i",
		"sine=duration=0.1", "-c:a", "aac", "-f", "mov", filename)
	if data, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("generate QuickTime audio: %v\n%s", err, data)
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
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/search?q=quicktime", http.StatusOK, &hits, root)
	if len(hits.Items) != 1 {
		t.Fatalf("got %d QuickTime search results", len(hits.Items))
	}
	mediaURL := hits.Items[0].MediaUrl
	direct := mediaRequest(t, application, http.MethodGet, mediaURL+"?formats=mov:aac", nil, http.StatusOK)
	if direct.Header().Get("Content-Type") != "video/quicktime" || direct.Header().Get("Accept-Ranges") != "bytes" {
		t.Fatalf("original QuickTime headers = %v", direct.Header())
	}
	transcoded := mediaRequest(t, application, http.MethodGet, mediaURL+"?formats=mp4:aac", nil, http.StatusOK)
	if transcoded.Header().Get("Content-Type") != "audio/mp4" || transcoded.Header().Get("Accept-Ranges") != "none" ||
		!bytes.Contains(transcoded.Body.Bytes(), []byte("moof")) {
		t.Fatalf("expected fragmented MP4, got headers %v and %d bytes", transcoded.Header(), transcoded.Body.Len())
	}
}

func testTranscodedMedia(t *testing.T, handler http.Handler, mediaURL, ffprobe string) {
	t.Helper()
	headers := map[string]string{"Range": "bytes=3-8", "If-None-Match": "*"}
	transcodeURL := mediaURL + "?formats=mp4:aac"
	// Before the first whole answer, whose copy is kept for later requests.
	head := mediaRequest(t, handler, http.MethodHead, transcodeURL, headers, http.StatusOK)
	if head.Header().Get("Content-Type") != "audio/mp4" || head.Header().Get("Accept-Ranges") != "none" ||
		head.Body.Len() != 0 || head.Flushed {
		t.Fatalf("transcode HEAD: headers %v, bytes %d, flushed %t", head.Header(), head.Body.Len(), head.Flushed)
	}

	// HTTP/1.0 can end a live transcode only by closing the connection,
	// which the client would read as a complete track.
	old := httptest.NewRequestWithContext(t.Context(), http.MethodGet, transcodeURL, nil)
	old.Proto, old.ProtoMajor, old.ProtoMinor = "HTTP/1.0", 1, 0
	http10 := httptest.NewRecorder()
	handler.ServeHTTP(http10, old)
	if http10.Code != http.StatusNotAcceptable || bytes.Contains(http10.Body.Bytes(), []byte("moof")) {
		t.Fatalf("HTTP/1.0 transcode: status %d, bytes %d", http10.Code, http10.Body.Len())
	}

	w := mediaRequest(t, handler, http.MethodGet, transcodeURL, headers, http.StatusOK)
	if w.Header().Get("Content-Type") != "audio/mp4" || w.Header().Get("Accept-Ranges") != "none" ||
		w.Header().Get("Content-Length") != "" || w.Header().Get("ETag") != "" || w.Header().Get("Content-Range") != "" ||
		w.Header().Get("Last-Modified") != "" || !w.Flushed || !bytes.Contains(w.Body.Bytes(), []byte("moof")) {
		t.Fatalf("transcode response: headers %v, bytes %d, flushed %t", w.Header(), w.Body.Len(), w.Flushed)
	}
	target := filepath.Join(t.TempDir(), "stream.mp4")
	if err := os.WriteFile(target, w.Body.Bytes(), 0o600); err != nil {
		t.Fatal(err)
	}
	probe := exec.CommandContext(t.Context(), ffprobe, "-v", "error", "-show_entries", "stream=codec_name,profile",
		"-of", "default=noprint_wrappers=1", target)
	if data, err := probe.CombinedOutput(); err != nil || !strings.Contains(strings.ReplaceAll(string(data), "\r\n", "\n"), "codec_name=aac\nprofile=LC") {
		t.Fatalf("transcode is not AAC-LC audio: %v\n%s", err, data)
	}

	both := mediaRequest(t, handler, http.MethodGet, mediaURL+"?formats=mp4:aac,mp3:mp3", nil, http.StatusOK)
	if both.Header().Get("Content-Type") != "audio/mpeg" || both.Header().Get("Accept-Ranges") != "bytes" {
		t.Fatalf("did not prefer the supported original: %v", both.Header())
	}
	mismatch := mediaRequest(t, handler, http.MethodGet, mediaURL+"?formats=mp4:mp3", nil, http.StatusNotAcceptable)
	assertMediaProblem(t, mismatch, http.StatusNotAcceptable)
}

func testSwappedMedia(t *testing.T, handler http.Handler, mediaURL, filename string) {
	t.Helper()
	original, err := os.Stat(filename)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(filename, filepath.Join(t.TempDir(), "original.mp3")); err != nil {
		t.Fatal(err)
	}
	assertMediaProblem(t, mediaRequest(t, handler, http.MethodGet, mediaURL, nil, http.StatusNotFound), http.StatusNotFound)

	// Keep both size and mtime to prove the original file stamp cannot be
	// reused by a replacement with the same superficial attributes.
	if err := os.WriteFile(filename, bytes.Repeat([]byte{42}, int(original.Size())), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(filename, original.ModTime(), original.ModTime()); err != nil {
		t.Fatal(err)
	}
	for _, suffix := range []string{"", "?formats=mp4:aac"} {
		w := mediaRequest(t, handler, http.MethodGet, mediaURL+suffix, nil, http.StatusConflict)
		assertMediaProblem(t, w, http.StatusConflict)
		if strings.Contains(w.Body.String(), filename) {
			t.Fatal("problem exposed the library path")
		}
	}
}

func mediaRequest(t *testing.T, handler http.Handler, method, url string, headers map[string]string, want int) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequestWithContext(t.Context(), method, url, nil)
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	w := httptest.NewRecorder()
	handler.ServeHTTP(w, req)
	if w.Code != want {
		t.Fatalf("%s %s returned %d, want %d, body length %d", method, url, w.Code, want, w.Body.Len())
	}
	return w
}

func assertMediaProblem(t *testing.T, w *httptest.ResponseRecorder, status int) {
	t.Helper()
	var problem apigen.Problem
	if err := json.Unmarshal(w.Body.Bytes(), &problem); err != nil || problem.Status != status ||
		w.Header().Get("Content-Type") != "application/problem+json" {
		t.Fatalf("invalid problem response: %v, headers %v, body %q", err, w.Header(), w.Body.Bytes())
	}
}
