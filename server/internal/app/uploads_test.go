package app

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

type uploadClient struct {
	t       *testing.T
	handler http.Handler
	who     caller.Caller
}

func (c uploadClient) do(method, path string, body []byte, headers map[string]string, want int, into any) {
	c.t.Helper()
	req := httptest.NewRequestWithContext(caller.With(c.t.Context(), c.who), method, APIBase+path, bytes.NewReader(body))
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	c.handler.ServeHTTP(rec, req)
	if rec.Code != want {
		c.t.Fatalf("%s %s = %d %s, want %d", method, path, rec.Code, rec.Body, want)
	}
	if into != nil {
		if err := json.Unmarshal(rec.Body.Bytes(), into); err != nil {
			c.t.Fatalf("%s %s: %v", method, path, err)
		}
	}
}

// send uploads content in chunks of at most chunk bytes and completes it.
func (c uploadClient) send(rootID, folder, name string, content []byte, chunk int) apigen.Upload {
	c.t.Helper()
	body, _ := json.Marshal(apigen.UploadRequest{RootId: rootID, Folder: &folder, FileName: name, Size: int64(len(content))})
	var u apigen.Upload
	c.do(http.MethodPost, "/uploads", body, map[string]string{"Content-Type": "application/json"}, http.StatusCreated, &u)
	for u.Offset < u.Size {
		end := min(u.Offset+int64(chunk), u.Size)
		c.do(http.MethodPatch, "/uploads/"+u.Id, content[u.Offset:end], map[string]string{
			"Content-Type": "application/octet-stream", "Upload-Offset": strconv.FormatInt(u.Offset, 10),
		}, http.StatusOK, &u)
	}
	c.do(http.MethodPost, "/uploads/"+u.Id+"/complete", nil, nil, http.StatusOK, &u)
	return u
}

func TestUploadsThroughTheAPI(t *testing.T) {
	spoken := t.TempDir()
	application := newLibraryApp(t, []config.LibraryRoot{{Path: spoken, Kind: config.Spoken}})
	admin := uploadClient{t, application, caller.Caller{Kind: caller.Device, ProfileID: "owner", Admin: true}}
	member := uploadClient{t, application, caller.Caller{Kind: caller.Device, ProfileID: "member"}}

	var policy apigen.UploadPolicy
	admin.do(http.MethodGet, "/uploads/policy", nil, nil, http.StatusOK, &policy)
	if !policy.Allowed || len(policy.Folders) != 1 || policy.Folders[0].Kind != apigen.Spoken ||
		strings.Contains(policy.Folders[0].Name, string(filepath.Separator)) {
		t.Fatalf("policy = %+v", policy)
	}
	var memberPolicy apigen.UploadPolicy
	member.do(http.MethodGet, "/uploads/policy", nil, nil, http.StatusOK, &memberPolicy)
	if memberPolicy.Allowed || len(memberPolicy.Folders) != 0 {
		t.Fatalf("member policy = %+v", memberPolicy)
	}
	member.do(http.MethodPost, "/uploads", []byte(`{"rootId":"x","fileName":"a.txt","size":1}`),
		map[string]string{"Content-Type": "application/json"}, http.StatusForbidden, nil)

	// A chunk larger than the API's usual 64 KiB body limit goes through.
	book := bytes.Repeat([]byte("It was a dark and stormy night.\n"), 6000)
	u := admin.send(policy.Folders[0].RootId, "Uploads", "Story.txt", book, 150_000)
	if !u.Completed || u.Path != "Uploads/Story.txt" || u.Indexed == nil || *u.Indexed {
		t.Fatalf("book upload = %+v", u)
	}
	if got, err := os.ReadFile(filepath.Join(spoken, "Uploads", "Story.txt")); err != nil || !bytes.Equal(got, book) {
		t.Fatalf("stored book: %v", err)
	}
	// Other operations keep the small body limit.
	admin.do(http.MethodPost, "/uploads", bytes.Repeat([]byte(" "), 100_000),
		map[string]string{"Content-Type": "application/json"}, http.StatusBadRequest, nil)
}

func TestUploadedAudioIsScannedIntoTheLibrary(t *testing.T) {
	ffmpeg, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	if _, err := exec.LookPath("ffprobe"); err != nil {
		t.Skip("ffprobe is unavailable")
	}
	source := filepath.Join(t.TempDir(), "tone.mp3")
	generate := exec.CommandContext(t.Context(), ffmpeg, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=1",
		"-metadata", "title=Uploaded Tone", "-metadata", "album=Synthetic Uploads", source)
	if out, err := generate.CombinedOutput(); err != nil {
		t.Fatalf("ffmpeg: %v %s", err, out)
	}
	audio, err := os.ReadFile(source)
	if err != nil {
		t.Fatal(err)
	}
	music := t.TempDir()
	application := newLibraryApp(t, []config.LibraryRoot{{Path: music, Kind: config.Music}})
	admin := uploadClient{t, application, caller.Caller{Kind: caller.LocalAdmin}}
	var policy apigen.UploadPolicy
	admin.do(http.MethodGet, "/uploads/policy", nil, nil, http.StatusOK, &policy)
	// Let the startup scan finish, so the upload gets its own one-file scan.
	// (During a running scan, the file is indexed by a full scan queued after it.)
	var startup apigen.LibraryScan
	admin.do(http.MethodPost, "/library/scans", nil, nil, http.StatusAccepted, &startup)
	waitLibraryScan(t, application, APIBase+"/library/scans/"+startup.Id, music)

	u := admin.send(policy.Folders[0].RootId, "", "tone.mp3", audio, 4096)
	if u.Indexed == nil || !*u.Indexed || u.ScanId == nil {
		t.Fatalf("audio upload = %+v", u)
	}
	scan := waitLibraryScan(t, application, APIBase+"/library/scans/"+*u.ScanId, music)
	if scan.State != apigen.Completed || scan.Added != 1 || *scan.Discovered != 1 {
		t.Fatalf("scan = %+v", scan)
	}
	var hits apigen.LibrarySearchPage
	libraryRequest(t, application, http.MethodGet, APIBase+"/library/search?q=Uploaded", http.StatusOK, &hits, music)
	if len(hits.Items) != 1 {
		t.Fatalf("search = %+v", hits)
	}

	// Text renamed to .mp3 is refused and discarded.
	body, _ := json.Marshal(apigen.UploadRequest{RootId: policy.Folders[0].RootId, FileName: "fake.mp3", Size: 4})
	admin.do(http.MethodPost, "/uploads", body, map[string]string{"Content-Type": "application/json"}, http.StatusCreated, &u)
	admin.do(http.MethodPatch, "/uploads/"+u.Id, []byte("text"), map[string]string{
		"Content-Type": "application/octet-stream", "Upload-Offset": "0",
	}, http.StatusOK, &u)
	admin.do(http.MethodPost, "/uploads/"+u.Id+"/complete", nil, nil, http.StatusBadRequest, nil)
	if _, err := os.Stat(filepath.Join(music, "fake.mp3")); !os.IsNotExist(err) {
		t.Fatalf("fake audio stored: %v", err)
	}
}
