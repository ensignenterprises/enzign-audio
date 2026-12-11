package remote

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"tailscale.com/types/key"
	"tailscale.com/types/logger"

	"github.com/tailscale/tailcat"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// testProfiles stands in for the profiles feature; rows also exist in the
// profiles table so device foreign keys hold.
type testProfiles map[string]testProfile

type testProfile struct {
	id    string
	admin bool
}

func (p testProfiles) FindByName(_ context.Context, name string) (string, error) {
	if tp, ok := p[strings.ToLower(name)]; ok {
		return tp.id, nil
	}
	return "", ErrProfileNotFound
}

func (p testProfiles) IsAdmin(_ context.Context, id string) (bool, error) {
	for _, tp := range p {
		if tp.id == id {
			return tp.admin, nil
		}
	}
	return false, ErrProfileNotFound
}

func openDB(t *testing.T) (*db.DB, testProfiles) {
	t.Helper()
	database, err := db.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	profiles := testProfiles{"owner": {"owner-id", true}, "member": {"member-id", false}}
	for name, p := range profiles {
		role := map[bool]string{true: "admin", false: "member"}[p.admin]
		if _, err := database.ExecContext(t.Context(), `INSERT INTO profiles
			(id, display_name, name_key, role, created_at_ms, updated_at_ms) VALUES (?, ?, ?, ?, 0, 0)`,
			p.id, name, name, role); err != nil {
			t.Fatal(err)
		}
	}
	return database, profiles
}

func startService(t *testing.T, database *db.DB, profiles Profiles, opts Options) *Service {
	t.Helper()
	svc := New(database, profiles, opts)
	t.Cleanup(func() { _ = svc.Close(context.Background()) })
	if err := svc.Serve(t.Context(), testAPI(svc)); err != nil {
		t.Fatal(err)
	}
	return svc
}

func asAdmin(t *testing.T) context.Context {
	return caller.With(t.Context(), caller.Caller{Kind: caller.LocalAdmin})
}

// testAPI stands in for the app's router: redeem, the caller's identity,
// and an endless stream for revocation tests.
func testAPI(svc *Service) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST "+RedeemPath, func(w http.ResponseWriter, r *http.Request) {
		var body struct{ Code, DeviceName string }
		_ = json.NewDecoder(r.Body).Decode(&body)
		paired, err := svc.Redeem(r.Context(), body.Code, body.DeviceName, "")
		if p, ok := problemFor(err); ok {
			w.WriteHeader(p.Status)
			return
		}
		_ = json.NewEncoder(w).Encode(paired)
	})
	mux.HandleFunc("DELETE /devices/{id}", func(w http.ResponseWriter, r *http.Request) {
		if err := svc.Revoke(r.Context(), r.PathValue("id")); err != nil {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	})
	mux.HandleFunc("GET /whoami", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(caller.From(r.Context()))
	})
	mux.HandleFunc("GET /stream", func(w http.ResponseWriter, r *http.Request) {
		chunk := bytes.Repeat([]byte("x"), 1024)
		for r.Context().Err() == nil {
			if _, err := w.Write(chunk); err != nil {
				return
			}
			w.(http.Flusher).Flush()
			time.Sleep(10 * time.Millisecond)
		}
	})
	return mux
}

// tunnel returns an HTTP client that reaches addr over tailcat as k.
func tunnel(t *testing.T, addr string, k key.NodePrivate) *http.Client {
	t.Helper()
	c := &tailcat.Client{Server: tailcat.Addr(addr), Key: k, Logf: logger.Discard}
	transport := &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		return c.DialTCPPort(ctx, 80)
	}}
	t.Cleanup(func() {
		transport.CloseIdleConnections()
		_ = c.Close()
	})
	return &http.Client{Transport: transport}
}

func get(ctx context.Context, c *http.Client, path string) (*http.Response, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "http://server"+path, nil)
	if err != nil {
		return nil, err
	}
	return c.Do(req)
}

func redeem(t *testing.T, c *http.Client, code, name string) (PairedDevice, int) {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
	defer cancel()
	body := fmt.Sprintf(`{"code":%q,"deviceName":%q}`, code, name)
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, "http://pair"+RedeemPath, strings.NewReader(body))
	resp, err := c.Do(req)
	if err != nil {
		t.Fatalf("redeem: %v", err)
	}
	defer func() { _ = resp.Body.Close() }()
	var paired PairedDevice
	if resp.StatusCode == http.StatusOK {
		if err := json.NewDecoder(resp.Body).Decode(&paired); err != nil {
			t.Fatal(err)
		}
	}
	return paired, resp.StatusCode
}

func whoami(ctx context.Context, c *http.Client) (caller.Caller, error) {
	resp, err := get(ctx, c, "/whoami")
	if err != nil {
		return caller.Caller{}, err
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		return caller.Caller{}, fmt.Errorf("whoami: %s", resp.Status)
	}
	var who caller.Caller
	return who, json.NewDecoder(resp.Body).Decode(&who)
}

// mustNotConnect checks that k cannot reach addr within a few seconds.
func mustNotConnect(t *testing.T, addr string, k key.NodePrivate) {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 4*time.Second)
	defer cancel()
	if who, err := whoami(ctx, tunnel(t, addr, k)); err == nil {
		t.Fatalf("unpaired key connected as %+v", who)
	}
}

func TestPairConnectAndRevoke(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{Enabled: true, Region: startRelay(t)})

	p, err := svc.CreatePairing(asAdmin(t), "Owner", false)
	if err != nil {
		t.Fatal(err)
	}
	link, err := url.Parse(p.Link)
	if err != nil || link.Scheme != "enzign-audio" || link.Host != "pair" ||
		link.Query().Get("addr") != p.Address || link.Query().Get("code") != p.Code {
		t.Fatalf("pairing link %q does not carry the address and code", p.Link)
	}
	if len(p.Code) != 26 || time.Until(p.ExpiresAt) > PairingTTL {
		t.Fatalf("pairing = %+v", p)
	}

	phone := key.NewNode()
	pairingClient := tunnel(t, p.Address, phone)
	if _, status := redeem(t, pairingClient, p.Code, "\tTest Phone "); status != http.StatusOK {
		t.Fatalf("redeem status %d", status)
	}
	devices, err := svc.List(asAdmin(t))
	if err != nil || len(devices) != 1 || devices[0].Name != "Test Phone" || devices[0].ProfileID != "owner-id" {
		t.Fatalf("devices = %+v, %v", devices, err)
	}
	if _, status := redeem(t, pairingClient, p.Code, "Another Phone"); status != http.StatusForbidden {
		t.Fatalf("second redeem status %d, want 403", status)
	}
	if p.Address == svc.currentNode().addr {
		t.Fatal("the pairing address is the main address")
	}

	mainAddr := svc.currentNode().addr
	phoneClient := tunnel(t, mainAddr, phone)
	who, err := whoami(t.Context(), phoneClient)
	if err != nil || who != (caller.Caller{Kind: caller.Device, DeviceID: devices[0].ID, ProfileID: "owner-id", Admin: true}) {
		t.Fatalf("phone caller = %+v, %v", who, err)
	}
	mustNotConnect(t, mainAddr, key.NewNode())

	stream, err := get(t.Context(), phoneClient, "/stream")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = stream.Body.Close() }()
	if _, err := io.ReadFull(stream.Body, make([]byte, 4096)); err != nil {
		t.Fatal(err)
	}
	if err := svc.Revoke(asAdmin(t), devices[0].ID); err != nil {
		t.Fatal(err)
	}
	ended := make(chan struct{})
	go func() {
		_, _ = io.Copy(io.Discard, stream.Body) // EOF or a reset both end the stream
		close(ended)
	}()
	select {
	case <-ended:
	case <-time.After(10 * time.Second):
		t.Fatal("revoking the device left its stream open")
	}
	mustNotConnect(t, mainAddr, phone)
	if err := svc.Revoke(asAdmin(t), devices[0].ID); !errors.Is(err, ErrDeviceNotFound) {
		t.Fatalf("second revoke: %v", err)
	}
}

func TestPairedDeviceReconnectsAfterRestart(t *testing.T) {
	database, profiles := openDB(t)
	region := startRelay(t)
	first := New(database, profiles, Options{Enabled: true, Region: region})
	if err := first.Serve(t.Context(), testAPI(first)); err != nil {
		t.Fatal(err)
	}
	p, err := first.CreatePairing(asAdmin(t), "member", false)
	if err != nil {
		t.Fatal(err)
	}
	phone := key.NewNode()
	paired, status := redeem(t, tunnel(t, p.Address, phone), p.Code, "Tablet")
	if status != http.StatusOK {
		t.Fatalf("redeem status %d", status)
	}
	if err := first.Close(t.Context()); err != nil {
		t.Fatal(err)
	}

	// A paired device makes the next start bring remote access up by itself,
	// at the same address.
	second := startService(t, database, profiles, Options{Enabled: true, Region: region})
	ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
	defer cancel()
	who, err := whoami(ctx, tunnel(t, paired.ServerAddress, phone))
	if err != nil || who.Kind != caller.Device || who.ProfileID != "member-id" || who.Admin {
		t.Fatalf("member caller after restart = %+v, %v", who, err)
	}
	if n := second.currentNode(); n == nil || n.addr != paired.ServerAddress {
		t.Fatal("the main address changed across a restart")
	}
}

func TestWrongCodesClosePairingAddress(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{Enabled: true, Region: startRelay(t)})
	p, err := svc.CreatePairing(asAdmin(t), "owner", false)
	if err != nil {
		t.Fatal(err)
	}
	client := tunnel(t, p.Address, key.NewNode())
	for range maxCodeFailures - 1 {
		if _, status := redeem(t, client, "WRONG", "Phone"); status != http.StatusForbidden {
			t.Fatalf("wrong code status %d", status)
		}
	}
	if _, status := redeem(t, client, strings.ToLower(p.Code), "Phone"); status != http.StatusForbidden {
		t.Fatalf("last wrong code status %d", status)
	}
	// The address is gone, so even the right code can't be redeemed.
	ctx, cancel := context.WithTimeout(t.Context(), 4*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, "http://pair"+RedeemPath,
		strings.NewReader(fmt.Sprintf(`{"code":%q,"deviceName":"Phone"}`, p.Code)))
	if resp, err := client.Do(req); err == nil {
		_ = resp.Body.Close()
		if resp.StatusCode == http.StatusOK {
			t.Fatal("redeemed a code after too many wrong attempts")
		}
	}
	if devices, _ := svc.List(asAdmin(t)); len(devices) != 0 {
		t.Fatalf("devices = %+v", devices)
	}
}

// With no relay configured, the server reuses the region saved at its first
// start for both its main and pairing nodes, so its address never changes.
func TestSavedRegionKeepsAddress(t *testing.T) {
	database, profiles := openDB(t)
	s := store{db: database}
	if _, err := s.identity(t.Context()); err != nil {
		t.Fatal(err)
	}
	if err := s.saveRegion(t.Context(), startRelay(t)); err != nil {
		t.Fatal(err)
	}
	first := New(database, profiles, Options{Enabled: true})
	if err := first.Serve(t.Context(), testAPI(first)); err != nil {
		t.Fatal(err)
	}
	p, err := first.CreatePairing(asAdmin(t), "owner", false)
	if err != nil {
		t.Fatal(err)
	}
	phone := key.NewNode()
	paired, status := redeem(t, tunnel(t, p.Address, phone), p.Code, "Phone")
	if status != http.StatusOK {
		t.Fatalf("redeem status %d", status)
	}
	if err := first.Close(t.Context()); err != nil {
		t.Fatal(err)
	}

	second := startService(t, database, profiles, Options{Enabled: true})
	ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
	defer cancel()
	if _, err := whoami(ctx, tunnel(t, paired.ServerAddress, phone)); err != nil {
		t.Fatalf("reconnect after restart: %v", err)
	}
	if n := second.currentNode(); n == nil || n.addr != paired.ServerAddress {
		t.Fatal("the main address changed across a restart")
	}
}

func pair(t *testing.T, svc *Service, profile string, phone key.NodePrivate) PairedDevice {
	t.Helper()
	p, err := svc.CreatePairing(asAdmin(t), profile, false)
	if err != nil {
		t.Fatal(err)
	}
	paired, status := redeem(t, tunnel(t, p.Address, phone), p.Code, "Phone")
	if status != http.StatusOK {
		t.Fatalf("redeem status %d", status)
	}
	return paired
}

// An admin app revoking itself gets its 204 before its connection closes.
func TestSelfRevokeAnswers(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{Enabled: true, Region: startRelay(t)})
	phone := key.NewNode()
	paired := pair(t, svc, "owner", phone)
	client := tunnel(t, paired.ServerAddress, phone)
	req, _ := http.NewRequestWithContext(t.Context(), http.MethodDelete, "http://server/devices/"+paired.ID, nil)
	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("self-revoke: %v", err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusNoContent {
		t.Fatalf("self-revoke status %d", resp.StatusCode)
	}
	time.Sleep(disconnectGrace + time.Second)
	mustNotConnect(t, paired.ServerAddress, phone)
}

// Pairing the same key again right after revoking it keeps the new pairing
// connected when the revocation's delayed disconnect fires.
func TestRepairDuringRevokeGrace(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{Enabled: true, Region: startRelay(t)})
	phone := key.NewNode()
	paired := pair(t, svc, "owner", phone)
	if err := svc.Revoke(asAdmin(t), paired.ID); err != nil {
		t.Fatal(err)
	}
	pair(t, svc, "member", phone)
	time.Sleep(disconnectGrace + time.Second)
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
	defer cancel()
	who, err := whoami(ctx, tunnel(t, paired.ServerAddress, phone))
	if err != nil || who.ProfileID != "member-id" {
		t.Fatalf("re-paired device = %+v, %v", who, err)
	}
}
