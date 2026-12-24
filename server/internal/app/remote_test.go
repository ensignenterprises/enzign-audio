package app

import (
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"net/url"
	"path/filepath"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/profiles"
)

// startDeviceServers serves the app as an anonymous TCP caller and as the
// local administrator.
func startDeviceServers(t *testing.T) (anonymous, admin *httptest.Server) {
	return startDeviceServersWith(t, true)
}

func startDeviceServersWith(t *testing.T, remote bool) (anonymous, admin *httptest.Server) {
	t.Helper()
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = remote
	database, err := db.Open(filepath.Join(t.TempDir(), "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	application, err := New(t.Context(), cfg, slog.New(slog.NewTextHandler(io.Discard, nil)), database, netip.AddrPort{})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })
	anonymous, admin = httptest.NewServer(application), httptest.NewServer(LocalAdmin(application))
	t.Cleanup(anonymous.Close)
	t.Cleanup(admin.Close)
	return anonymous, admin
}

// None of these requests start tailcat: they fail, or only read, first.
func TestDeviceEndpoints(t *testing.T) {
	anonymous, admin := startDeviceServers(t)
	_, adminOff := startDeviceServersWith(t, false)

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
		{"pair with no LAN listener configured", adminOff, http.MethodPost, "/devices/pairings", `{"profileName":"owner"}`, http.StatusConflict, "home-network-unavailable"},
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

// Paired members can browse and play but not start scans, which can prune
// the catalog.
func TestLibraryScanNeedsAdminDevice(t *testing.T) {
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = false
	database, err := db.Open(filepath.Join(t.TempDir(), "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	application, err := New(t.Context(), cfg, slog.New(slog.NewTextHandler(io.Discard, nil)), database, netip.AddrPort{})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })
	for _, tc := range []struct {
		admin  bool
		status int
	}{{false, http.StatusForbidden}, {true, http.StatusAccepted}} {
		req := httptest.NewRequestWithContext(caller.With(t.Context(), caller.Caller{Kind: caller.Device, Admin: tc.admin}),
			http.MethodPost, APIBase+"/library/scans?acceptLargeRemovals=true", nil)
		rec := httptest.NewRecorder()
		application.ServeHTTP(rec, req)
		if rec.Code != tc.status {
			t.Fatalf("admin=%v scan status = %d, want %d", tc.admin, rec.Code, tc.status)
		}
	}
}

func TestOversizedPairingBodyRejected(t *testing.T) {
	_, admin := startDeviceServers(t)
	body := `{"profileName":"` + strings.Repeat("x", 70<<10) + `"}`
	resp, err := http.Post(admin.URL+APIBase+"/devices/pairings", "application/json", strings.NewReader(body)) //nolint:gosec // test server URL
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("status = %d, want 400", resp.StatusCode)
	}
}

func TestLANMemberPermissions(t *testing.T) {
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = false
	database, err := db.Open(filepath.Join(t.TempDir(), "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.MustParseAddrPort("127.0.0.1:8090"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })
	member, err := profiles.New(database).Create(t.Context(), "Member", profiles.Member)
	if err != nil {
		t.Fatal(err)
	}

	request := func(h http.Handler, method, path, body string, auth []string, want int) *httptest.ResponseRecorder {
		t.Helper()
		req := httptest.NewRequestWithContext(t.Context(), method, APIBase+path, strings.NewReader(body))
		req.Header["Authorization"] = auth
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != want {
			t.Fatalf("%s %s = %d, want %d", method, path, rec.Code, want)
		}
		return rec
	}

	create := request(LocalAdmin(application), http.MethodPost, "/devices/pairings", `{"profileName":"Member"}`, nil, http.StatusCreated)
	var p apigen.Pairing
	if err := json.Unmarshal(create.Body.Bytes(), &p); err != nil {
		t.Fatal(err)
	}
	link, err := url.Parse(p.Link)
	if err != nil {
		t.Fatal(err)
	}
	id := link.Query().Get("id")
	body, err := json.Marshal(apigen.RedeemPairingRequest{Code: p.Code, DeviceName: "Member Phone", PairingId: &id})
	if err != nil {
		t.Fatal(err)
	}
	redeem := request(application.LAN, http.MethodPost, "/devices/pairings/redeem", string(body), nil, http.StatusOK)
	var paired apigen.PairedDevice
	if err := json.Unmarshal(redeem.Body.Bytes(), &paired); err != nil || paired.ProfileId != member.ID || paired.Lan == nil {
		t.Fatal("LAN pairing did not grant the member profile")
	}
	bearer := "Bearer " + paired.Lan.Credential
	request(application.LAN, http.MethodGet, "/library/albums", "", []string{bearer}, http.StatusOK)
	request(application.LAN, http.MethodGet, "/library/albums", "", []string{bearer, "Bearer invalid"}, http.StatusUnauthorized)
	request(application.LAN, http.MethodPost, "/library/scans", "", []string{bearer}, http.StatusForbidden)
	request(application.LAN, http.MethodGet, "/devices", "", []string{bearer}, http.StatusForbidden)
	request(application.LAN, http.MethodDelete, "/devices/"+paired.DeviceId, "", []string{bearer}, http.StatusForbidden)
}
