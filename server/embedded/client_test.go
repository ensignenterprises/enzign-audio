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
	"strconv"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

// client talks to an engine the way the apps do.
type client struct {
	t          *testing.T
	http       *http.Client
	base       string
	credential string
}

func open(t *testing.T, data string) *Engine {
	t.Helper()
	engine, err := Open(data, phoneFormats)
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

func connect(t *testing.T, engine *Engine) *client {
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
	return &client{t: t, http: &http.Client{Transport: transport, Timeout: 5 * time.Second}, base: engine.Address() + "/", credential: engine.Credential()}
}

func (c *client) get(path string, want int, result any) []byte {
	c.t.Helper()
	return c.do(http.MethodGet, path, nil, nil, want, result)
}

func (c *client) put(path string, body any) {
	c.t.Helper()
	data, err := json.Marshal(body)
	if err != nil {
		c.t.Fatal(err)
	}
	c.do(http.MethodPut, path, data, http.Header{"Content-Type": {"application/json"}}, http.StatusOK, nil)
}

func (c *client) do(method, path string, body []byte, headers http.Header, want int, result any) []byte {
	c.t.Helper()
	req, err := http.NewRequestWithContext(c.t.Context(), method, c.base+path, bytes.NewReader(body))
	if err != nil {
		c.t.Fatal(err)
	}
	req.Header.Set("Authorization", "Bearer "+c.credential)
	for key, values := range headers {
		req.Header[key] = values
	}
	req.Host = req.Header.Get("Host")
	resp, err := c.http.Do(req)
	if err != nil {
		c.t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		c.t.Fatal(err)
	}
	if resp.StatusCode != want {
		c.t.Fatalf("%s %s returned %d, want %d: %s", method, path, resp.StatusCode, want, data)
	}
	if result != nil {
		if err := json.Unmarshal(data, result); err != nil {
			c.t.Fatal(err)
		}
	}
	return data
}

// until repeats a read while the import's scan finishes.
func (c *client) until(path string, result any, done func() bool) {
	c.t.Helper()
	for deadline := time.Now().Add(10 * time.Second); time.Now().Before(deadline); time.Sleep(10 * time.Millisecond) {
		if c.get(path, http.StatusOK, result); done() {
			return
		}
	}
	c.t.Fatalf("%s did not settle: %+v", path, result)
}

func (c *client) folders() (music, spoken string) {
	c.t.Helper()
	var policy apigen.UploadPolicy
	c.get("api/v1/uploads/policy", http.StatusOK, &policy)
	if !policy.Allowed || len(policy.Folders) != 2 {
		c.t.Fatalf("upload policy got %+v", policy)
	}
	for _, folder := range policy.Folders {
		if string(folder.Kind) == "music" {
			music = folder.RootId
		} else {
			spoken = folder.RootId
		}
	}
	return music, spoken
}

func (c *client) add(folder, path string) []byte {
	c.t.Helper()
	data, err := os.ReadFile(path)
	if err != nil {
		c.t.Fatal(err)
	}
	c.upload(folder, filepath.Base(path), data, http.StatusOK)
	return data
}

func (c *client) upload(folder, name string, data []byte, want int) []byte {
	c.t.Helper()
	body, err := json.Marshal(apigen.UploadRequest{RootId: folder, FileName: name, Size: int64(len(data))})
	if err != nil {
		c.t.Fatal(err)
	}
	var upload apigen.Upload
	c.do(http.MethodPost, "api/v1/uploads", body, http.Header{"Content-Type": {"application/json"}}, http.StatusCreated, &upload)
	c.do(http.MethodPatch, "api/v1/uploads/"+upload.Id, data,
		http.Header{"Content-Type": {"application/octet-stream"}, "Upload-Offset": {strconv.FormatInt(upload.Offset, 10)}}, http.StatusOK, nil)
	return c.do(http.MethodPost, "api/v1/uploads/"+upload.Id+"/complete", nil, nil, want, nil)
}

func syntheticAudio(t *testing.T) string {
	t.Helper()
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("synthetic fixture generation requires ffmpeg")
	}
	dir := t.TempDir()
	generate := exec.CommandContext(t.Context(), "go", "run", ".", "-out", dir)
	generate.Dir = "../../tests/fixtures"
	if output, err := generate.CombinedOutput(); err != nil {
		t.Fatalf("generate synthetic fixtures: %v\n%s", err, output)
	}
	return dir
}
