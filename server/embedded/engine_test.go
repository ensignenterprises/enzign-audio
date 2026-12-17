package embedded

import (
	"bytes"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestEmbeddedEngine(t *testing.T) {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("synthetic fixture generation requires ffmpeg")
	}
	fixtures, root, data := t.TempDir(), t.TempDir(), t.TempDir()
	generate := exec.CommandContext(t.Context(), "go", "run", ".", "-out", fixtures)
	generate.Dir = "../../tests/fixtures"
	if output, err := generate.CombinedOutput(); err != nil {
		t.Fatalf("generate synthetic fixtures: %v\n%s", err, output)
	}
	for _, name := range []string{"chapters.m4b", "Synthetic Reader.txt"} {
		if err := os.Rename(filepath.Join(fixtures, name), filepath.Join(root, name)); err != nil {
			t.Fatal(err)
		}
	}
	t.Setenv("PATH", t.TempDir()) // The engine has no FFmpeg or FFprobe on PATH.
	started := time.Now()
	engine := start(t, data, root)
	t.Logf("start with a fresh database: %s", time.Since(started))
	client := pinnedClient(t, engine)
	base, credential := engine.BaseURL(), engine.Credential()
	request(t, client, base+"api/v1/ebooks", "", http.MethodGet, nil, nil, http.StatusUnauthorized, nil)
	request(t, client, base+"api/v1/ebooks", "wrong", http.MethodGet, nil, nil, http.StatusUnauthorized, nil)
	request(t, client, base+"api/v1/devices/pairings/redeem", "", http.MethodPost, nil, nil, http.StatusUnauthorized, nil)
	request(t, client, base+"api/v1/ebooks", credential, http.MethodGet, nil, http.Header{"Host": {"other.invalid"}}, http.StatusNotFound, nil)

	var shelf apigen.EbookPage
	request(t, client, base+"api/v1/ebooks", credential, http.MethodGet, nil, nil, http.StatusOK, &shelf)
	if len(shelf.Items) != 1 || shelf.Items[0].Title != "Synthetic Reader" {
		t.Fatalf("unexpected ebook shelf: %+v", shelf)
	}
	bookBytes := request(t, client, base+"api/v1/ebooks/"+shelf.Items[0].Id+"/content", credential, http.MethodGet, nil, nil, http.StatusOK, nil)
	if string(bookBytes) != "A synthetic book for the reader.\n" {
		t.Fatal("unexpected ebook bytes")
	}

	var books apigen.LibraryBookPage
	for deadline := time.Now().Add(5 * time.Second); time.Now().Before(deadline); {
		request(t, client, base+"api/v1/library/books", credential, http.MethodGet, nil, nil, http.StatusOK, &books)
		if len(books.Items) != 0 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if len(books.Items) != 1 || books.Items[0].Title != "Synthetic Story" || books.Items[0].DurationMs != 3000 {
		t.Fatalf("unexpected audio catalog: %+v", books)
	}
	t.Logf("fresh start through first indexed audiobook: %s", time.Since(started))
	var detail apigen.LibraryBookDetail
	bookID := books.Items[0].Id
	var search apigen.LibrarySearchPage
	request(t, client, base+"api/v1/library/search?q=Synthetic", credential, http.MethodGet, nil, nil, http.StatusOK, &search)
	if len(search.Items) != 1 || search.Items[0].BookId == nil || *search.Items[0].BookId != bookID {
		t.Fatalf("unexpected full-text search: %+v", search)
	}
	request(t, client, base+"api/v1/library/books/"+bookID, credential, http.MethodGet, nil, nil, http.StatusOK, &detail)
	if len(detail.Parts) != 1 {
		t.Fatalf("unexpected book parts: %+v", detail.Parts)
	}
	part := detail.Parts[0]
	audio, err := os.ReadFile(filepath.Join(root, "chapters.m4b"))
	if err != nil {
		t.Fatal(err)
	}
	trackURL := base + "api/v1/media/tracks/" + part.Id
	partial := request(t, client, trackURL, credential, http.MethodGet, nil, http.Header{"Range": {"bytes=10-19"}}, http.StatusPartialContent, nil)
	if !bytes.Equal(partial, audio[10:20]) {
		t.Fatal("audio range did not match the original file")
	}
	request(t, client, trackURL+"?formats=mp4:aac", credential, http.MethodGet, nil, nil, http.StatusOK, nil)
	progressURL := "api/v1/me/progress/book/" + bookID
	update, err := json.Marshal(apigen.ProgressUpdate{TrackId: &part.Id, PositionMs: 1000})
	if err != nil {
		t.Fatal(err)
	}
	request(t, client, base+progressURL, credential, http.MethodPut, update, http.Header{"Content-Type": {"application/json"}}, http.StatusOK, nil)

	if err := engine.Close(); err != nil {
		t.Fatal(err)
	}
	started = time.Now()
	reopened := start(t, data, root)
	t.Logf("start with an existing database: %s", time.Since(started))
	if reopened.Credential() == credential || reopened.Pin() != engine.Pin() {
		t.Fatal("restart should rotate the bearer and retain the TLS pin")
	}
	base = reopened.BaseURL()
	request(t, client, base+progressURL, credential, http.MethodGet, nil, nil, http.StatusUnauthorized, nil)
	var saved apigen.Progress
	request(t, client, base+progressURL, reopened.Credential(), http.MethodGet, nil, nil, http.StatusOK, &saved)
	if saved.PositionMs != 1000 {
		t.Fatalf("unexpected saved progress: %+v", saved)
	}
}

func start(t *testing.T, data, root string) *Engine {
	t.Helper()
	engine, err := Start(data, root)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if err := engine.Close(); err != nil {
			t.Error(err)
		}
	})
	return engine
}

func pinnedClient(t *testing.T, engine *Engine) *http.Client {
	t.Helper()
	transport := &http.Transport{TLSClientConfig: &tls.Config{
		// The engine self-signs. Validate its pin, expiry and IP instead of a
		// public certificate chain, as the native pinned client does.
		InsecureSkipVerify: true, // #nosec G402 -- VerifyConnection checks the peer.
		VerifyConnection: func(state tls.ConnectionState) error {
			leaf := state.PeerCertificates[0]
			actual := sha256.Sum256(leaf.RawSubjectPublicKeyInfo)
			if base64.RawURLEncoding.EncodeToString(actual[:]) != engine.Pin() || time.Now().After(leaf.NotAfter) {
				return errors.New("wrong loopback certificate")
			}
			return leaf.VerifyHostname("127.0.0.1")
		},
	}}
	t.Cleanup(transport.CloseIdleConnections)
	return &http.Client{Transport: transport, Timeout: 3 * time.Second}
}

func request(t *testing.T, client *http.Client, url, token, method string, body []byte, headers http.Header, want int, result any) []byte {
	t.Helper()
	req, err := http.NewRequestWithContext(t.Context(), method, url, bytes.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	for key, values := range headers {
		req.Header[key] = values
	}
	req.Host = req.Header.Get("Host")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	if resp.StatusCode != want {
		t.Fatalf("%s %s returned %d, want %d: %s", method, req.URL.Path, resp.StatusCode, want, data)
	}
	if result != nil {
		if err := json.Unmarshal(data, result); err != nil {
			t.Fatal(err)
		}
	}
	return data
}
