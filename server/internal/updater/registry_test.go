package updater

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/http"
	"net/http/httptest"
	"runtime"
	"strings"
	"testing"
)

func digest(document string) string {
	sum := sha256.Sum256([]byte(document))
	return "sha256:" + hex.EncodeToString(sum[:])
}

// serve publishes an image as ":beta" and returns a client and the digest.
func serve(t *testing.T, tamper func(path, body string) string) (*Registry, string) {
	t.Helper()
	config := `{"config":{"Labels":{"` + titleLabel + `":"Enzign Archive","` + versionLabel + `":"0.2.0-dev.7"}}}`
	manifest := `{"config":{"digest":"` + digest(config) + `"}}`
	index := fmt.Sprintf(`{"manifests":[{"digest":%q,"platform":{"os":"unknown","architecture":"unknown"}},{"digest":%q,"platform":{"os":"linux","architecture":%q}}]}`,
		digest("attestation"), digest(manifest), runtime.GOARCH)
	documents := map[string]string{
		"/v2/some/image/manifests/beta":                index,
		"/v2/some/image/manifests/" + digest(manifest): manifest,
		"/v2/some/image/blobs/" + digest(config):       config,
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/token" {
			_, _ = fmt.Fprintf(w, `{"token":"for %s"}`, r.URL.Query().Get("scope"))
			return
		}
		body, ok := documents[r.URL.Path]
		if !ok || r.Header.Get("Authorization") != "Bearer for repository:some/image:pull" {
			http.NotFound(w, r)
			return
		}
		_, _ = w.Write([]byte(tamper(r.URL.Path, body)))
	}))
	t.Cleanup(srv.Close)
	return &Registry{client: srv.Client(), base: srv.URL, name: "some/image", tokens: true}, digest(index)
}

func TestResolve(t *testing.T) {
	registry, want := serve(t, func(_, body string) string { return body })
	got, err := registry.Resolve(t.Context(), "beta")
	if err != nil || got != (Release{Digest: want, Title: "Enzign Archive", Version: "0.2.0-dev.7"}) {
		t.Fatalf("resolved %+v, %v", got, err)
	}
}

func TestResolveRefusesAVersionTheDigestDoesNotCover(t *testing.T) {
	registry, _ := serve(t, func(path, body string) string {
		if strings.Contains(path, "/blobs/") {
			return strings.Replace(body, "dev.7", "dev.9", 1)
		}
		return body
	})
	if got, err := registry.Resolve(t.Context(), "beta"); err == nil {
		t.Fatalf("accepted %+v", got)
	}
}
