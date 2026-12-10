package app

import (
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/household"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

func newServer(t *testing.T) (*httptest.Server, *db.DB) {
	t.Helper()
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	database, err := db.Open(filepath.Join(cfg.DataDir, "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	application, err := New(t.Context(), cfg, slog.New(slog.NewTextHandler(io.Discard, nil)), database)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })
	srv := httptest.NewServer(application)
	t.Cleanup(srv.Close)
	return srv, database
}

// getJSON fetches url, decodes the body into the optional destination and returns
// the status code and headers.
func getJSON(t *testing.T, url, token string, into any) (int, http.Header) {
	t.Helper()
	req, err := http.NewRequestWithContext(t.Context(), http.MethodGet, url, nil)
	if err != nil {
		t.Fatal(err)
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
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

func firstAdminToken(t *testing.T, database *db.DB) string {
	t.Helper()
	var token string
	err := household.New(database).CreateFirstAdmin(t.Context(), "Fixture Admin", "Fixture Device", func(value string) error {
		token = value
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	return token
}

func TestHealth(t *testing.T) {
	srv, _ := newServer(t)
	var h apigen.Health
	status, header := getJSON(t, srv.URL+APIBase+"/system/health", "", &h)
	if status != http.StatusOK || h.Status != "ok" {
		t.Fatalf("status %d, body %+v", status, h)
	}
	if header.Get(httpx.RequestIDHeader) == "" {
		t.Fatal("health response is missing a request ID")
	}
}

func TestHealthWithDatabaseUnavailable(t *testing.T) {
	srv, database := newServer(t)
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	var problem apigen.GetHealth503ApplicationProblemPlusJSONResponse
	status, header := getJSON(t, srv.URL+APIBase+"/system/health", "", &problem)
	if status != http.StatusServiceUnavailable || problem.Status != status || problem.Title != "Database unavailable" {
		t.Fatalf("status %d, body %+v", status, problem)
	}
	if ct := header.Get("Content-Type"); ct != "application/problem+json" {
		t.Fatalf("content type %q", ct)
	}
	if problem.Type == nil || *problem.Type != "https://github.com/ensignenterprises/enzign-audio/problems/database-unavailable" {
		t.Fatalf("unexpected problem type: %v", problem.Type)
	}
}

func TestSystemInfo(t *testing.T) {
	srv, _ := newServer(t)
	var info apigen.SystemInfo
	status, _ := getJSON(t, srv.URL+APIBase+"/system/info", "", &info)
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
	srv, _ := newServer(t)
	status, header := getJSON(t, srv.URL+"/nope", "", nil)
	if status != http.StatusNotFound {
		t.Fatalf("status %d", status)
	}
	if ct := header.Get("Content-Type"); ct != "application/problem+json" {
		t.Fatalf("content type %q", ct)
	}
}

func TestWrongMethodIs405Problem(t *testing.T) {
	srv, _ := newServer(t)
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
	var p apigen.Problem
	if err := json.NewDecoder(resp.Body).Decode(&p); err != nil || p.Status != http.StatusMethodNotAllowed {
		t.Fatalf("problem body: %+v, %v", p, err)
	}
}
