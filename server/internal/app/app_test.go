package app

import (
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

func newServer(t *testing.T) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(New(config.Defaults(), slog.New(slog.NewTextHandler(io.Discard, nil))))
	t.Cleanup(srv.Close)
	return srv
}

// getJSON fetches url, decodes the body into into (if non-nil) and returns
// the status code and headers.
func getJSON(t *testing.T, url string, into any) (int, http.Header) {
	t.Helper()
	resp, err := http.Get(url) //nolint:gosec // test server URL
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	if into != nil {
		if err := json.NewDecoder(resp.Body).Decode(into); err != nil {
			t.Fatalf("decode %s: %v", url, err)
		}
	}
	return resp.StatusCode, resp.Header
}

func TestHealth(t *testing.T) {
	srv := newServer(t)
	var h apigen.Health
	status, _ := getJSON(t, srv.URL+APIBase+"/system/health", &h)
	if status != http.StatusOK || h.Status != "ok" {
		t.Fatalf("status %d, body %+v", status, h)
	}
}

func TestSystemInfo(t *testing.T) {
	srv := newServer(t)
	var info apigen.SystemInfo
	status, _ := getJSON(t, srv.URL+APIBase+"/system/info", &info)
	if status != http.StatusOK {
		t.Fatalf("status %d", status)
	}
	if info.Name != "Enzign Audio" || len(info.ApiVersions) != 1 || info.ApiVersions[0] != "v1" {
		t.Fatalf("unexpected info %+v", info)
	}
	if info.Capabilities == nil {
		t.Fatal("capabilities must be an empty array, not null")
	}
}

func TestUnknownRouteIsProblem(t *testing.T) {
	srv := newServer(t)
	status, header := getJSON(t, srv.URL+"/nope", nil)
	if status != http.StatusNotFound {
		t.Fatalf("status %d", status)
	}
	if ct := header.Get("Content-Type"); ct != "application/problem+json" {
		t.Fatalf("content type %q", ct)
	}
}

func TestWrongMethodIs405Problem(t *testing.T) {
	srv := newServer(t)
	resp, err := http.Post(srv.URL+APIBase+"/system/health", "application/json", nil)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusMethodNotAllowed {
		t.Fatalf("status %d, want 405", resp.StatusCode)
	}
	if allow := resp.Header.Get("Allow"); allow == "" {
		t.Fatal("405 must carry an Allow header")
	}
	if ct := resp.Header.Get("Content-Type"); ct != "application/problem+json" {
		t.Fatalf("content type %q", ct)
	}
	var p struct{ Status int }
	if err := json.NewDecoder(resp.Body).Decode(&p); err != nil || p.Status != http.StatusMethodNotAllowed {
		t.Fatalf("problem body: %+v, %v", p, err)
	}
}
