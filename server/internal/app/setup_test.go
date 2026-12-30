package app

import (
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"net/url"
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

// The setup page names a person by ID, so a rename in another window can't
// turn a member's code into an admin's.
func TestPairingByIDIgnoresTheName(t *testing.T) {
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = false
	database, err := db.Open(filepath.Join(cfg.DataDir, "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.MustParseAddrPort("192.0.2.1:8090"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })
	var member apigen.Profile
	ask(t, application, local, http.MethodPost, "/profiles", `{"displayName":"Test Member"}`, &member)
	var pairing apigen.Pairing
	// "Owner" is the admin's name.
	if status := ask(t, application, local, http.MethodPost, "/devices/pairings", `{"profileName":"Owner","profileId":"`+member.Id+`"}`, &pairing); status != http.StatusCreated {
		t.Fatalf("pairing: %d", status)
	}
	link, err := url.Parse(pairing.Link)
	if err != nil {
		t.Fatal(err)
	}
	req := httptest.NewRequest(http.MethodPost, APIBase+"/devices/pairings/redeem",
		strings.NewReader(`{"code":"`+pairing.Code+`","pairingId":"`+link.Query().Get("id")+`","deviceName":"Test Phone"}`))
	req.Header.Set("Content-Type", "application/json")
	rec := httptest.NewRecorder()
	application.LAN.ServeHTTP(rec, req)
	var paired apigen.PairedDevice
	if err := json.Unmarshal(rec.Body.Bytes(), &paired); err != nil || paired.ProfileId != member.Id {
		t.Fatalf("paired with %q, want the member: %s", paired.ProfileId, rec.Body)
	}
	if status := ask(t, application, local, http.MethodPost, "/devices/pairings", `{"profileName":"Owner","profileId":"missing"}`, nil); status != http.StatusNotFound {
		t.Fatalf("unknown ID: %d", status)
	}
}

// The server follows its PC to a new address and says so on the page while a
// phone that knows only the old one is paired.
func TestServerFollowsItsHomeAddress(t *testing.T) {
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = false
	database, err := db.Open(filepath.Join(cfg.DataDir, "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	// It starts without a network.
	application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.MustParseAddrPort("127.0.0.1:4533"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })
	at := netip.Addr{}
	move := func(to string) apigen.ServerSetup {
		t.Helper()
		if to == "" {
			at = netip.Addr{}
		} else {
			at = netip.MustParseAddr(to)
		}
		if err := application.moveHome(t.Context(), 4533, func() (netip.Addr, bool) { return at, at.IsValid() }); err != nil {
			t.Fatal(err)
		}
		var state apigen.ServerSetup
		ask(t, application, local, http.MethodGet, "/system/setup", "", &state)
		return state
	}
	if state := move(""); state.HomeAddress || state.HomeOrigin != nil || *state.HomeMoved {
		t.Fatalf("without a network: %+v", state)
	}
	if state := move("192.0.2.1"); !state.HomeAddress || *state.HomeOrigin != "https://192.0.2.1:4533" || *state.HomeMoved {
		t.Fatalf("with a network: %+v", state)
	}
	pair := func() {
		t.Helper()
		var pairing apigen.Pairing
		ask(t, application, local, http.MethodPost, "/devices/pairings", `{"profileName":"Owner"}`, &pairing)
		link, err := url.Parse(pairing.Link)
		if err != nil {
			t.Fatal(err)
		}
		req := httptest.NewRequest(http.MethodPost, APIBase+"/devices/pairings/redeem",
			strings.NewReader(`{"code":"`+pairing.Code+`","pairingId":"`+link.Query().Get("id")+`","deviceName":"Test Phone"}`))
		req.Header.Set("Content-Type", "application/json")
		rec := httptest.NewRecorder()
		application.LAN.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("redeem: %d %s", rec.Code, rec.Body)
		}
	}
	pair()
	if state := move("192.0.2.2"); *state.HomeOrigin != "https://192.0.2.2:4533" || !*state.HomeMoved {
		t.Fatalf("after moving: %+v", state)
	}
	// A second phone pairs before anyone saw to the first. Back at the first
	// address, the second one is lost.
	pair()
	if state := move("192.0.2.1"); !*state.HomeMoved {
		t.Fatal("no warning for the second phone")
	}
	if state := move(""); state.HomeAddress || state.HomeOrigin != nil || *state.HomeMoved {
		t.Fatalf("after losing the network: %+v", state)
	}
	move("192.0.2.1")
	var state apigen.ServerSetup
	ask(t, application, local, http.MethodPatch, "/system/setup", `{"homeMoveSeen":true}`, &state)
	if *state.HomeMoved {
		t.Fatal("the warning stayed")
	}
	if state := move("192.0.2.3"); !*state.HomeMoved {
		t.Fatal("no warning for the first phone, which knows the address it was left at")
	}
}
