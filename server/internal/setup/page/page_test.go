package page

import (
	"io"
	"log/slog"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
)

// openPage starts a page whose API answers with who the caller is.
func openPage(t *testing.T) (p *Page, origin, code string) {
	t.Helper()
	p = New(slog.New(slog.DiscardHandler))
	p.api = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if caller.From(r.Context()).Kind != caller.LocalAdmin || r.Header.Get("Authorization") != "" {
			w.WriteHeader(http.StatusTeapot)
		}
	})
	t.Cleanup(p.Close)
	code = mustCode(t, p, &origin)
	return p, origin, code
}

func mustCode(t *testing.T, p *Page, origin *string) string {
	t.Helper()
	address, _, err := p.NewCode(time.Now())
	if err != nil {
		t.Fatal(err)
	}
	before, code, ok := strings.Cut(address, "/#")
	if !ok || !strings.HasPrefix(before, "http://127.0.0.1:") {
		t.Fatalf("address %q", address)
	}
	*origin = before
	return code
}

type request struct {
	method, path, body, host, origin, key string
}

func (r request) send(t *testing.T, base string) (int, http.Header, string) {
	t.Helper()
	req, err := http.NewRequestWithContext(t.Context(), r.method, base+r.path, strings.NewReader(r.body))
	if err != nil {
		t.Fatal(err)
	}
	if r.host != "" {
		req.Host = r.host
	}
	if r.origin != "" {
		req.Header.Set("Origin", r.origin)
	}
	if r.key != "" {
		req.Header.Set("Authorization", "Bearer "+r.key)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	return resp.StatusCode, resp.Header, string(body)
}

func signIn(t *testing.T, origin, code string) (string, int) {
	t.Helper()
	status, _, body := request{method: "POST", path: "/session", origin: origin, body: `{"code":"` + code + `"}`}.send(t, origin)
	key := strings.TrimSuffix(strings.TrimPrefix(strings.TrimSpace(body), `{"key":"`), `"}`)
	return key, status
}

func TestPageOpensOnceWithACode(t *testing.T) {
	p, origin, code := openPage(t)
	if status, _, _ := (request{method: "GET", path: "/api/v1/devices"}).send(t, origin); status != http.StatusUnauthorized {
		t.Fatalf("API without a key: %d", status)
	}
	if _, status := signIn(t, origin, "WRONG"); status != http.StatusForbidden {
		t.Fatalf("wrong code: %d", status)
	}
	key, status := signIn(t, origin, code)
	if status != http.StatusOK || len(key) < 40 {
		t.Fatalf("right code: %d", status)
	}
	if _, status := signIn(t, origin, code); status != http.StatusForbidden {
		t.Fatalf("used code: %d", status)
	}
	if status, _, _ := (request{method: "GET", path: "/api/v1/devices", key: key}).send(t, origin); status != http.StatusOK {
		t.Fatalf("API with the key: %d", status)
	}
	if status, _, _ := (request{method: "GET", path: "/api/v1/devices", key: key + "A"}).send(t, origin); status != http.StatusUnauthorized {
		t.Fatalf("API with a wrong key: %d", status)
	}

	// The keys end with the page.
	p.Close()
	if _, _, err := p.NewCode(time.Now()); err == nil {
		t.Fatal("a closed page gave out a code")
	}
}

func TestCodesExpireAndAreLimited(t *testing.T) {
	p, origin, code := openPage(t)
	if _, ok := p.redeem(code, time.Now().Add(codeTTL)); ok {
		t.Fatal("an expired code worked")
	}
	first := mustCode(t, p, &origin)
	for range maxCodes {
		mustCode(t, p, &origin)
	}
	if _, ok := p.redeem(first, time.Now()); ok || len(p.codes) != maxCodes {
		t.Fatalf("the oldest of too many codes stayed: %d", len(p.codes))
	}
}

func TestPageRefusesOtherWebsites(t *testing.T) {
	_, origin, code := openPage(t)
	key, _ := signIn(t, origin, code)
	port := origin[strings.LastIndexByte(origin, ':'):]
	for _, tc := range []struct {
		name string
		request
		want int
	}{
		{"own read", request{method: "GET", path: "/api/v1/devices"}, http.StatusOK},
		{"own change", request{method: "POST", path: "/api/v1/profiles", origin: origin}, http.StatusOK},
		{"change without an origin", request{method: "POST", path: "/api/v1/profiles"}, http.StatusForbidden},
		{"another site", request{method: "POST", path: "/api/v1/profiles", origin: "https://evil.example"}, http.StatusForbidden},
		{"another site reading", request{method: "GET", path: "/api/v1/devices", origin: "https://evil.example"}, http.StatusForbidden},
		{"another port", request{method: "POST", path: "/api/v1/profiles", origin: "http://127.0.0.1:1"}, http.StatusForbidden},
		{"a sandboxed frame", request{method: "POST", path: "/api/v1/profiles", origin: "null"}, http.StatusForbidden},
		{"a rebound name", request{method: "GET", path: "/", host: "evil.example" + port}, http.StatusForbidden},
		{"localhost", request{method: "GET", path: "/", host: "localhost" + port}, http.StatusForbidden},
	} {
		tc.key = key
		if status, header, _ := tc.send(t, origin); status != tc.want || header.Get("Access-Control-Allow-Origin") != "" {
			t.Errorf("%s: %d, want %d", tc.name, status, tc.want)
		}
	}
}

func TestPageFiles(t *testing.T) {
	_, origin, _ := openPage(t)
	for file, kind := range map[string]string{
		"/": "text/html; charset=utf-8", "/app.js": "text/javascript; charset=utf-8", "/app.css": "text/css; charset=utf-8",
	} {
		status, header, body := request{method: "GET", path: file}.send(t, origin)
		if status != http.StatusOK || header.Get("Content-Type") != kind || body == "" {
			t.Errorf("%s: %d %q", file, status, header.Get("Content-Type"))
		}
		if policy := header.Get("Content-Security-Policy"); !strings.Contains(policy, "default-src 'none'") ||
			!strings.Contains(policy, "frame-ancestors 'none'") || header.Get("Cache-Control") != "no-store" {
			t.Errorf("%s: headers %v", file, header)
		}
	}
	if status, _, _ := (request{method: "GET", path: "/missing.js"}).send(t, origin); status != http.StatusNotFound {
		t.Errorf("missing file: %d", status)
	}
}

func TestPageDrawsOnlyPairingLinks(t *testing.T) {
	_, origin, code := openPage(t)
	key, _ := signIn(t, origin, code)
	link := request{method: "POST", path: "/qr", origin: origin, key: key, body: "enzign-audio://pair?addr=a&code=b"}
	if status, header, body := link.send(t, origin); status != http.StatusOK || header.Get("Content-Type") != "image/svg+xml" ||
		!strings.HasPrefix(body, "<svg") || strings.Contains(body, "pair") {
		t.Fatalf("QR code: %d %q", status, header.Get("Content-Type"))
	}
	link.body = "https://evil.example"
	if status, _, _ := link.send(t, origin); status != http.StatusBadRequest {
		t.Fatalf("another link: %d", status)
	}
	link.key = ""
	if status, _, _ := link.send(t, origin); status != http.StatusUnauthorized {
		t.Fatalf("without a key: %d", status)
	}
}

// A key is for looking after the server, not for its library or more codes.
func TestKeyOpensOnlyWhatThePageUses(t *testing.T) {
	_, origin, code := openPage(t)
	key, _ := signIn(t, origin, code)
	for _, tc := range []struct {
		method, path string
		want         int
	}{
		{"GET", "/api/v1/library/folders?path=%2Fhome", http.StatusOK},
		{"POST", "/api/v1/devices/some-id/approval", http.StatusOK},
		{"DELETE", "/api/v1/profiles/some-id", http.StatusOK},
		{"POST", "/api/v1/system/setup/codes", http.StatusForbidden},
		{"GET", "/api/v1/library/music", http.StatusForbidden},
		{"GET", "/api/v1/media/tracks/some-id", http.StatusForbidden},
		{"GET", "/api/v1/devices/../library/music", http.StatusForbidden},
		{"GET", "/api/v1/profiles/some-id", http.StatusForbidden},
	} {
		r := request{method: tc.method, path: tc.path, origin: origin, key: key}
		if status, _, _ := r.send(t, origin); status != tc.want {
			t.Errorf("%s %s: %d, want %d", tc.method, tc.path, status, tc.want)
		}
	}
}
