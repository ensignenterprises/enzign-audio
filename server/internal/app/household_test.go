package app

import (
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"net/url"
	"path/filepath"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// household is a server with a LAN listener and no remote access, for
// tests that act as paired devices.
type household struct {
	t   *testing.T
	app *App
	db  *db.DB
}

func newHousehold(t *testing.T) *household {
	t.Helper()
	return householdWithShelf(t, "")
}

func householdWithShelf(t *testing.T, dir string) *household {
	t.Helper()
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = false
	cfg.EbookDir = dir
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
	return &household{t: t, app: application, db: database}
}

// do sends a request as the local admin (bearer "") or as a paired device,
// checks the status, and decodes a JSON body into out when out is not nil.
func (h *household) do(bearer, method, path, body string, want int, out any) {
	h.t.Helper()
	req := httptest.NewRequestWithContext(h.t.Context(), method, APIBase+path, strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	handler := LocalAdmin(h.app)
	if bearer != "" {
		req.Header.Set("Authorization", "Bearer "+bearer)
		handler = h.app.LAN
	}
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != want {
		h.t.Fatalf("%s %s = %d, want %d: %s", method, path, rec.Code, want, rec.Body)
	}
	if out != nil {
		if err := json.Unmarshal(rec.Body.Bytes(), out); err != nil {
			h.t.Fatalf("%s %s: decode: %v", method, path, err)
		}
	}
}

// pair pairs a device with the named profile over home-network HTTPS and
// returns its bearer credential.
func (h *household) pair(profileName string) (bearer string, device apigen.PairedDevice) {
	h.t.Helper()
	body, err := json.Marshal(apigen.PairingRequest{ProfileName: profileName})
	if err != nil {
		h.t.Fatal(err)
	}
	var p apigen.Pairing
	h.do("", http.MethodPost, "/devices/pairings", string(body), http.StatusCreated, &p)
	link, err := url.Parse(p.Link)
	if err != nil {
		h.t.Fatal(err)
	}
	id := link.Query().Get("id")
	body, err = json.Marshal(apigen.RedeemPairingRequest{Code: p.Code, DeviceName: profileName + " phone", PairingId: &id})
	if err != nil {
		h.t.Fatal(err)
	}
	req := httptest.NewRequestWithContext(h.t.Context(), http.MethodPost, APIBase+"/devices/pairings/redeem", strings.NewReader(string(body)))
	rec := httptest.NewRecorder()
	h.app.LAN.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		h.t.Fatalf("redeem = %d: %s", rec.Code, rec.Body)
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &device); err != nil || device.Lan == nil {
		h.t.Fatalf("redeem response = %s, %v", rec.Body, err)
	}
	return device.Lan.Credential, device
}

// addMember creates a member profile through the API as the local admin.
func (h *household) addMember(name string) apigen.Profile {
	h.t.Helper()
	var p apigen.Profile
	h.do("", http.MethodPost, "/profiles", `{"displayName":"`+name+`"}`, http.StatusCreated, &p)
	return p
}

// seedLibrary writes a small synthetic catalog: album "album-1" with tracks
// "track-1" and "track-2", and book "book-1" with parts "part-1" and "part-2".
func (h *household) seedLibrary() {
	h.t.Helper()
	const track = `INSERT INTO library_tracks (id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns,
		scan_generation, title, collection, album_id, book_id, track_number, duration_ms, codec, has_cover,
		normalized_tags, raw_tags, chapters) VALUES (?, 'root-1', ?, 1, 1, 1, 0, ?, ?, ?, ?, ?, ?, 'mp3', 0, '{}', '{}', '[]')`
	for _, step := range []struct {
		query string
		args  []any
	}{
		{`INSERT INTO library_roots (id, path, kind) VALUES ('root-1', '/fictional', 'music')`, nil},
		{`INSERT INTO library_albums (id, group_key) VALUES ('album-1', 'test album')`, nil},
		{`INSERT INTO library_books (id, root_id, group_key) VALUES ('book-1', 'root-1', 'test book')`, nil},
		{track, []any{"track-1", "a/1.mp3", "Test Song One", "Test Album", "album-1", nil, 1, 60000}},
		{track, []any{"track-2", "a/2.mp3", "Test Song Two", "Test Album", "album-1", nil, 2, 90000}},
		{track, []any{"part-1", "b/1.mp3", "Test Part One", "Test Book", nil, "book-1", 1, 600000}},
		{track, []any{"part-2", "b/2.mp3", "Test Part Two", "Test Book", nil, "book-1", 2, 700000}},
	} {
		if _, err := h.db.ExecContext(h.t.Context(), step.query, step.args...); err != nil {
			h.t.Fatal(err)
		}
	}
}

func TestMemberProfiles(t *testing.T) {
	h := newHousehold(t)
	friend := h.addMember("Test Friend")
	if friend.Role != apigen.Member {
		t.Fatalf("new profile role = %q, want member", friend.Role)
	}
	h.do("", http.MethodPost, "/profiles", `{"displayName":"test friend"}`, http.StatusConflict, nil)
	h.do("", http.MethodPost, "/profiles", `{"displayName":"  "}`, http.StatusBadRequest, nil)
	h.do("", http.MethodPost, "/profiles", `{"displayName":"X","role":"owner"}`, http.StatusBadRequest, nil)
	h.do("", http.MethodGet, "/me", "", http.StatusNotFound, nil)

	member, device := h.pair("TEST FRIEND")
	if device.ProfileId != friend.Id {
		t.Fatalf("paired profile = %s, want %s", device.ProfileId, friend.Id)
	}
	var me apigen.Me
	h.do(member, http.MethodGet, "/me", "", http.StatusOK, &me)
	if me.DeviceId != device.DeviceId || me.Profile.DisplayName != "Test Friend" || me.Profile.Role != apigen.Member {
		t.Fatalf("me = %+v", me)
	}

	// A member browses but administers nothing.
	h.do(member, http.MethodGet, "/library/albums", "", http.StatusOK, nil)
	for _, r := range []struct{ method, path, body string }{
		{http.MethodGet, "/profiles", ""},
		{http.MethodPost, "/profiles", `{"displayName":"Sneaky","role":"admin"}`},
		{http.MethodPatch, "/profiles/" + friend.Id, `{"displayName":"Boss"}`},
		{http.MethodDelete, "/profiles/" + friend.Id, ""},
		{http.MethodGet, "/devices", ""},
		{http.MethodPost, "/devices/pairings", `{"profileName":"Test Friend"}`},
		{http.MethodDelete, "/devices/" + device.DeviceId, ""},
		{http.MethodPost, "/library/scans", ""},
	} {
		h.do(member, r.method, r.path, r.body, http.StatusForbidden, nil)
	}

	var renamed apigen.Profile
	h.do("", http.MethodPatch, "/profiles/"+friend.Id, `{"displayName":"Test Pal"}`, http.StatusOK, &renamed)
	h.do(member, http.MethodGet, "/me", "", http.StatusOK, &me)
	if renamed.DisplayName != "Test Pal" || me.Profile.DisplayName != "Test Pal" {
		t.Fatalf("after rename: %+v, me %+v", renamed, me)
	}
	h.do("", http.MethodPatch, "/profiles/missing", `{"displayName":"X"}`, http.StatusNotFound, nil)

	var list apigen.ProfileList
	h.do("", http.MethodGet, "/profiles", "", http.StatusOK, &list)
	if len(list.Items) != 2 {
		t.Fatalf("profiles = %+v", list.Items)
	}

	// Deleting the profile signs its device out.
	h.do("", http.MethodDelete, "/profiles/"+friend.Id, "", http.StatusNoContent, nil)
	h.do(member, http.MethodGet, "/me", "", http.StatusUnauthorized, nil)
	h.do("", http.MethodDelete, "/profiles/"+friend.Id, "", http.StatusNotFound, nil)
	var devices apigen.DeviceList
	h.do("", http.MethodGet, "/devices", "", http.StatusOK, &devices)
	if len(devices.Items) != 0 {
		t.Fatalf("devices after delete = %+v", devices.Items)
	}
}

func TestAdminProfileLimits(t *testing.T) {
	h := newHousehold(t)
	var list apigen.ProfileList
	h.do("", http.MethodGet, "/profiles", "", http.StatusOK, &list)
	owner := list.Items[0]
	h.do("", http.MethodDelete, "/profiles/"+owner.Id, "", http.StatusConflict, nil)

	second := apigen.Profile{}
	h.do("", http.MethodPost, "/profiles", `{"displayName":"Test Second Admin","role":"admin"}`, http.StatusCreated, &second)
	ownerDevice, _ := h.pair(owner.DisplayName)
	// An admin device can manage others but not delete its own profile.
	h.do(ownerDevice, http.MethodGet, "/profiles", "", http.StatusOK, nil)
	h.do(ownerDevice, http.MethodDelete, "/profiles/"+owner.Id, "", http.StatusConflict, nil)
	h.do(ownerDevice, http.MethodDelete, "/profiles/"+second.Id, "", http.StatusNoContent, nil)
}
