package app

import (
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// None of these requests start tailcat: they fail, or only read, first.
func TestDeviceEndpoints(t *testing.T) {
	start := func(remote bool) (anonymous, admin *httptest.Server) {
		cfg := config.Defaults()
		cfg.Remote = remote
		database, err := db.Open(filepath.Join(t.TempDir(), "enzign-audio.db"))
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = database.Close() })
		application, err := New(t.Context(), cfg, slog.New(slog.NewTextHandler(io.Discard, nil)), database)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = application.Close(t.Context()) })
		anonymous, admin = httptest.NewServer(application), httptest.NewServer(LocalAdmin(application))
		t.Cleanup(anonymous.Close)
		t.Cleanup(admin.Close)
		return anonymous, admin
	}
	anonymous, admin := start(true)
	_, adminOff := start(false)

	for _, tc := range []struct {
		name         string
		srv          *httptest.Server
		method, path string
		body         string
		status       int
		problemType  string
	}{
		{"anonymous list", anonymous, http.MethodGet, "/devices", "", http.StatusForbidden, "admin-required"},
		{"anonymous pair", anonymous, http.MethodPost, "/devices/pairings", `{"profileName":"Owner"}`, http.StatusForbidden, "admin-required"},
		{"anonymous revoke", anonymous, http.MethodDelete, "/devices/x", "", http.StatusForbidden, "admin-required"},
		{"redeem over TCP", anonymous, http.MethodPost, "/devices/pairings/redeem", `{"code":"x","deviceName":"Phone"}`, http.StatusForbidden, "not-a-pairing-address"},
		{"redeem over the admin socket", admin, http.MethodPost, "/devices/pairings/redeem", `{"code":"x","deviceName":"Phone"}`, http.StatusForbidden, "not-a-pairing-address"},
		{"admin list", admin, http.MethodGet, "/devices", "", http.StatusOK, ""},
		{"admin revoke unknown", admin, http.MethodDelete, "/devices/x", "", http.StatusNotFound, "device-not-found"},
		{"pair unknown profile", admin, http.MethodPost, "/devices/pairings", `{"profileName":"Nobody"}`, http.StatusNotFound, "profile-not-found"},
		{"pair without a body", admin, http.MethodPost, "/devices/pairings", `{`, http.StatusBadRequest, ""},
		{"pair with remote access off", adminOff, http.MethodPost, "/devices/pairings", `{"profileName":"owner"}`, http.StatusConflict, "remote-access-off"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			req, err := http.NewRequestWithContext(t.Context(), tc.method, tc.srv.URL+APIBase+tc.path, strings.NewReader(tc.body))
			if err != nil {
				t.Fatal(err)
			}
			req.Header.Set("Content-Type", "application/json")
			resp, err := http.DefaultClient.Do(req)
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = resp.Body.Close() }()
			if resp.StatusCode != tc.status {
				t.Fatalf("status = %d, want %d", resp.StatusCode, tc.status)
			}
			if tc.status == http.StatusOK {
				var list apigen.DeviceList
				if err := json.NewDecoder(resp.Body).Decode(&list); err != nil || list.Items == nil || len(list.Items) != 0 {
					t.Fatalf("device list = %+v, %v", list, err)
				}
				return
			}
			var problem apigen.Problem
			if err := json.NewDecoder(resp.Body).Decode(&problem); err != nil {
				t.Fatal(err)
			}
			if tc.problemType != "" && (problem.Type == nil || !strings.HasSuffix(*problem.Type, "/"+tc.problemType)) {
				t.Fatalf("problem = %+v, want type %s", problem, tc.problemType)
			}
		})
	}
}
