package app

import (
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// setupServer runs the app on dataDir until the returned stop is called.
func setupServer(t *testing.T, cfg config.Config) (application *App, stop func()) {
	t.Helper()
	database, err := db.Open(filepath.Join(cfg.DataDir, "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	application, err = New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{})
	if err != nil {
		t.Fatal(err)
	}
	stopped := false
	stop = func() {
		if !stopped {
			stopped = true
			_ = application.Close(t.Context())
			_ = database.Close()
		}
	}
	t.Cleanup(stop)
	return application, stop
}

func ask(t *testing.T, h http.Handler, who caller.Caller, method, path, body string, into any) int {
	t.Helper()
	req := httptest.NewRequest(method, APIBase+path, strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req.WithContext(caller.With(t.Context(), who)))
	if into != nil {
		if err := json.Unmarshal(rec.Body.Bytes(), into); err != nil {
			t.Fatalf("%s %s: %v in %s", method, path, err, rec.Body)
		}
	}
	return rec.Code
}

var local = caller.Caller{Kind: caller.LocalAdmin}

func TestSetupSettingsApplyAtOnceAndLast(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("USERPROFILE", home)
	books := filepath.Join(home, "Books")
	if err := os.Mkdir(books, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(books, "Test Book.txt"), []byte("synthetic"), 0o600); err != nil {
		t.Fatal(err)
	}
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	application, stop := setupServer(t, cfg)

	member := caller.Caller{Kind: caller.Device, DeviceID: "d", ProfileID: "p"}
	var policy apigen.UploadPolicy
	if ask(t, application, member, http.MethodGet, "/uploads/policy", "", &policy); policy.Allowed {
		t.Fatal("members may upload before anyone allowed it")
	}
	change, err := json.Marshal(map[string]any{
		"awayFromHome": false, "memberUploads": true, "ebookFolder": books, "finished": true,
		"relay": map[string]any{"host": "Relay.Example.net", "derpPort": 8443},
	})
	if err != nil {
		t.Fatal(err)
	}
	var state apigen.ServerSetup
	if status := ask(t, application, local, http.MethodPatch, "/system/setup", string(change), &state); status != http.StatusOK {
		t.Fatalf("change: %d", status)
	}
	check := func(application *App) {
		t.Helper()
		if ask(t, application, member, http.MethodGet, "/uploads/policy", "", &policy); !policy.Allowed {
			t.Error("members may not upload")
		}
		var shelf apigen.EbookPage
		if ask(t, application, local, http.MethodGet, "/ebooks", "", &shelf); len(shelf.Items) != 1 {
			t.Errorf("shelf = %+v", shelf)
		}
		var state apigen.ServerSetup
		ask(t, application, local, http.MethodGet, "/system/setup", "", &state)
		s := state.Settings
		if s.AwayFromHome || !s.MemberUploads || !s.Finished || s.EbookFolder == nil || s.Relay == nil ||
			s.Relay.Host != "relay.example.net" || *s.Relay.DerpPort != 8443 || *s.Relay.StunPort != 3478 {
			t.Errorf("settings = %+v", s)
		}
		// Off means that a new pairing is for home, which this test has no address for.
		if status := ask(t, application, local, http.MethodPost, "/devices/pairings", `{"profileName":"Owner"}`, nil); status != http.StatusConflict {
			t.Errorf("pairing while away-from-home is off: %d", status)
		}
	}
	check(application)
	stop()
	restarted, stop := setupServer(t, cfg)
	check(restarted)
	stop()

	// A start-up flag wins and can't be changed on the page. The saved choice
	// stays for when the flag goes.
	cfg.MemberUploads, cfg.Fixed.MemberUploads = false, true
	flagged, _ := setupServer(t, cfg)
	if ask(t, flagged, local, http.MethodGet, "/system/setup", "", &state); state.Settings.MemberUploads || !slices.Equal(state.Managed, []apigen.ServerSettingName{apigen.MemberUploads}) {
		t.Fatalf("with a flag: %+v", state)
	}
	if status := ask(t, flagged, local, http.MethodPatch, "/system/setup", `{"memberUploads":true}`, nil); status != http.StatusConflict {
		t.Fatalf("changing a flag's setting: %d", status)
	}
}

func TestSetupRejectsBadSettings(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("USERPROFILE", home)
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	application, _ := setupServer(t, cfg)
	for _, body := range []string{
		`{"relay":{"host":"192.0.2.1"}}`, `{"relay":{"host":"relay.example.net","derpPort":70000}}`,
		`{"ebookFolder":"relative"}`, `{"finished":true,"ebookFolder":` + quote(t, filepath.Join(home, "missing")) + `}`,
	} {
		if status := ask(t, application, local, http.MethodPatch, "/system/setup", body, nil); status != http.StatusBadRequest {
			t.Errorf("%s: %d", body, status)
		}
	}
	var state apigen.ServerSetup
	if ask(t, application, local, http.MethodGet, "/system/setup", "", &state); state.Settings.Finished || state.Settings.Relay != nil {
		t.Fatalf("a rejected change was kept: %+v", state.Settings)
	}
}

func quote(t *testing.T, text string) string {
	t.Helper()
	raw, err := json.Marshal(text)
	if err != nil {
		t.Fatal(err)
	}
	return string(raw)
}

// Even an admin's phone can't reach the setup operations.
func TestSetupIsForThisComputerOnly(t *testing.T) {
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	application, _ := setupServer(t, cfg)
	for name, who := range map[string]caller.Caller{
		"anonymous": {}, "admin phone": {Kind: caller.Device, DeviceID: "d", ProfileID: "p", Admin: true},
	} {
		for _, op := range [][3]string{
			{http.MethodGet, "/system/setup", ""}, {http.MethodPatch, "/system/setup", `{"finished":true}`},
			{http.MethodPost, "/system/setup/codes", ""}, {http.MethodPost, "/system/backups", ""},
		} {
			if status := ask(t, application, who, op[0], op[1], op[2], nil); status != http.StatusForbidden {
				t.Errorf("%s %s %s: %d", name, op[0], op[1], status)
			}
		}
	}
}

// The page works against the real API: a code, a key, a change, a backup.
func TestSetupPageReachesTheAPI(t *testing.T) {
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = false
	application, stop := setupServer(t, cfg)
	var code apigen.SetupCode
	if status := ask(t, application, local, http.MethodPost, "/system/setup/codes", "", &code); status != http.StatusCreated {
		t.Fatalf("code: %d", status)
	}
	origin, secret, _ := strings.Cut(code.Url, "/#")
	send := func(method, path, body, key string) (int, []byte) {
		req, err := http.NewRequestWithContext(t.Context(), method, origin+path, strings.NewReader(body))
		if err != nil {
			t.Fatal(err)
		}
		req.Header.Set("Origin", origin)
		req.Header.Set("Content-Type", "application/json")
		if key != "" {
			req.Header.Set("Authorization", "Bearer "+key)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = resp.Body.Close() }()
		raw, err := io.ReadAll(resp.Body)
		if err != nil {
			t.Fatal(err)
		}
		return resp.StatusCode, raw
	}
	_, raw := send(http.MethodPost, "/session", `{"code":"`+secret+`"}`, "")
	var session struct{ Key string }
	if err := json.Unmarshal(raw, &session); err != nil {
		t.Fatal(err)
	}
	if status, _ := send(http.MethodPatch, APIBase+"/system/setup", `{"finished":true}`, session.Key); status != http.StatusOK {
		t.Fatalf("change: %d", status)
	}
	status, raw := send(http.MethodPost, APIBase+"/system/backups", "", session.Key)
	var backup apigen.ServerBackup
	if err := json.Unmarshal(raw, &backup); err != nil || status != http.StatusCreated {
		t.Fatalf("backup: %d %s", status, raw)
	}
	if info, err := os.Stat(backup.Path); err != nil || info.Size() == 0 {
		t.Fatalf("backup file: %v", err)
	}
	var state apigen.ServerSetup
	if ask(t, application, local, http.MethodGet, "/system/setup", "", &state); state.Backup == nil || !state.Backup.CreatedAt.Equal(backup.CreatedAt) {
		t.Fatalf("latest backup = %+v", state.Backup)
	}
	stop()
	if resp, err := http.Get(origin); err == nil { //nolint:gosec // the test's own page
		_ = resp.Body.Close()
		t.Fatal("the page outlived the server")
	}
}
