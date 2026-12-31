package remote

import (
	"context"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"tailscale.com/types/key"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
)

func TestTailcatPairingAlsoGrantsLANAndSharesRevocation(t *testing.T) {
	database, profiles := openDB(t)
	svc := New(database, profiles, Options{Enabled: true, Region: startRelay(t)})
	t.Cleanup(func() { _ = svc.Close(context.Background()) })
	if _, err := svc.EnableLAN(t.Context(), netip.MustParseAddrPort("192.0.2.10:8090")); err != nil {
		t.Fatal(err)
	}
	if err := svc.Serve(t.Context(), testAPI(svc)); err != nil {
		t.Fatal(err)
	}
	p, err := svc.CreatePairing(asAdmin(t), "member", false, 0)
	if err != nil {
		t.Fatal(err)
	}
	phone := key.NewNode()
	// One connection, as in the app: a second with the same key would compete
	// with it at the relay, and the pairing address closes after ten seconds.
	pairing := tunnel(t, p.Address, phone)
	paired, status := redeem(t, pairing, p.Code, "Phone")
	if status != http.StatusOK || paired.LAN == nil || paired.LAN.Address != svc.lan.address ||
		paired.LAN.Pin != svc.lan.pin || paired.ServerAddress == paired.LAN.Address {
		t.Fatal("tailcat redemption did not return both transports")
	}
	if _, status := redeem(t, pairing, p.Code, "Phone"); status != http.StatusForbidden {
		t.Fatalf("reusing code returned %d", status)
	}

	// The LAN credential of a pending device is refused like its key.
	pending := httptest.NewRequestWithContext(t.Context(), http.MethodGet, "/whoami", nil)
	pending.Header.Set("Authorization", "Bearer "+paired.LAN.Credential)
	rec := httptest.NewRecorder()
	svc.LANHandler(testAPI(svc)).ServeHTTP(rec, pending)
	if rec.Code != http.StatusForbidden || !strings.Contains(rec.Body.String(), "device-pending-approval") {
		t.Fatalf("pending LAN credential: %d %s", rec.Code, rec.Body)
	}
	if err := svc.Approve(asAdmin(t), paired.ID); err != nil {
		t.Fatal(err)
	}

	remoteCaller, err := whoami(t.Context(), tunnel(t, paired.ServerAddress, phone))
	if err != nil || remoteCaller.DeviceID != paired.ID || remoteCaller.Admin {
		t.Fatalf("main tailcat caller = %+v, %v", remoteCaller, err)
	}
	devices, err := svc.List(asAdmin(t))
	if err != nil || len(devices) != 1 || devices[0].ID != paired.ID {
		t.Fatal("pairing did not create exactly one device")
	}

	inside, released := make(chan context.Context, 1), make(chan struct{})
	handler := svc.LANHandler(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		inside <- r.Context()
		<-released
	}))
	t.Cleanup(func() { close(released) })
	req := httptest.NewRequestWithContext(t.Context(), http.MethodGet, "/stream", nil)
	req.Header.Set("Authorization", "Bearer "+paired.LAN.Credential)
	rec = httptest.NewRecorder()
	done := make(chan struct{})
	go func() {
		defer close(done)
		handler.ServeHTTP(rec, req)
	}()
	var active context.Context
	select {
	case active = <-inside:
	case <-done:
		t.Fatalf("LAN credential failed with status %d", rec.Code)
	}
	if c := caller.From(active); c != remoteCaller {
		t.Fatalf("LAN caller = %+v, tailcat caller = %+v", c, remoteCaller)
	}
	if err := svc.Revoke(asAdmin(t), paired.ID); err != nil {
		t.Fatal(err)
	}
	if active.Err() == nil {
		t.Fatal("LAN request was still live after revocation")
	}
	after := httptest.NewRecorder()
	svc.LANHandler(http.NotFoundHandler()).ServeHTTP(after, req)
	if after.Code != http.StatusUnauthorized {
		t.Fatalf("revoked LAN request returned %d", after.Code)
	}
	if svc.allowClient(phone.Public()) {
		t.Fatal("revoked device is still admitted over tailcat")
	}
}

func TestHomePairingDoesNotCreateTailcatIdentity(t *testing.T) {
	t.Setenv("TS_DEBUG_ADDR", "true")
	database, profiles := openDB(t)
	opts := Options{Enabled: true}
	first := New(database, profiles, opts)
	if _, err := first.EnableLAN(t.Context(), netip.MustParseAddrPort("127.0.0.1:8090")); err != nil {
		t.Fatal(err)
	}
	p, err := first.CreatePairing(asAdmin(t), "member", true, 0)
	if err != nil {
		t.Fatal(err)
	}
	u, err := url.Parse(p.Link)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.WithValue(t.Context(), pairingContext{}, pairingRequest{})
	for range maxCodeFailures {
		_, err = first.Redeem(ctx, "wrong", "Phone", u.Query().Get("id"))
		if !errors.Is(err, ErrInvalidCode) {
			t.Fatalf("wrong code returned %v", err)
		}
	}
	if _, err := first.Redeem(ctx, p.Code, "Phone", u.Query().Get("id")); !errors.Is(err, ErrInvalidCode) {
		t.Fatal("locked-out LAN code was accepted")
	}
	p, err = first.CreatePairing(asAdmin(t), "member", true, 0)
	if err != nil {
		t.Fatal(err)
	}
	u, err = url.Parse(p.Link)
	if err != nil {
		t.Fatal(err)
	}
	paired, err := first.Redeem(ctx, p.Code, "Phone", u.Query().Get("id"))
	if err != nil || paired.LAN == nil {
		t.Fatal("home pairing did not issue a credential")
	}
	raw, err := base64.RawURLEncoding.DecodeString(paired.LAN.Credential)
	if err != nil || len(raw) != 32 {
		t.Fatal("LAN credential is not a 256-bit token")
	}
	digest := sha256.Sum256(raw)
	stored, err := first.store.deviceByDigest(ctx, digest)
	if err != nil || stored.ID != paired.ID {
		t.Fatal("LAN pairing did not store the token's SHA-256 digest")
	}
	if first.currentNode() != nil {
		t.Fatal("home pairing started tailcat")
	}
	if err := first.Close(t.Context()); err != nil {
		t.Fatal(err)
	}

	second := startService(t, database, profiles, opts)
	// Wait for any startup job after cancellation. A local-only device
	// must not take the tailcat branch in the first place.
	if exists, err := second.store.hasRemoteDevices(t.Context()); err != nil || exists {
		t.Fatalf("home pairing marked remote-capable: %t, %v", exists, err)
	}
	if err := second.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := database.QueryRowContext(t.Context(), "SELECT count(*) FROM remote_identity").Scan(&count); err != nil || count != 0 {
		t.Fatalf("home pairing or restart created %d tailcat identities: %v", count, err)
	}
}

// A move keeps the identity: the pin and the credentials stay good.
func TestMoveHome(t *testing.T) {
	database, profiles := openDB(t)
	svc := New(database, profiles, Options{})
	t.Cleanup(func() { _ = svc.Close(context.Background()) })
	cfg, err := svc.EnableLAN(t.Context(), netip.MustParseAddrPort("127.0.0.1:4533"))
	if err != nil {
		t.Fatal(err)
	}
	if _, reachable := svc.HomeAddress(); reachable {
		t.Fatal("loopback counts as a home address")
	}
	before, err := svc.CreatePairing(asAdmin(t), "Owner", true, 0)
	if err != nil {
		t.Fatal(err)
	}
	if err := svc.MoveHome(t.Context(), netip.MustParseAddrPort("192.0.2.7:4533")); err != nil {
		t.Fatal(err)
	}
	if address, reachable := svc.HomeAddress(); address != "https://192.0.2.7:4533" || !reachable {
		t.Fatalf("home address = %s, %v", address, reachable)
	}
	after, err := svc.CreatePairing(asAdmin(t), "Owner", true, 0)
	if err != nil {
		t.Fatal(err)
	}
	old, err := url.Parse(before.Link)
	if err != nil {
		t.Fatal(err)
	}
	moved, err := url.Parse(after.Link)
	if err != nil {
		t.Fatal(err)
	}
	if moved.Query().Get("pin") != old.Query().Get("pin") || moved.Query().Get("addr") != "https://192.0.2.7:4533" {
		t.Fatal("the new code does not keep the pin and name the new address")
	}
	ctx := context.WithValue(t.Context(), pairingContext{}, pairingRequest{})
	// The old code waits for its address to come back, and tells the phone
	// where the server is now.
	if paired, err := svc.Redeem(ctx, before.Code, "Phone", old.Query().Get("id")); err != nil || paired.LAN.Address != "https://192.0.2.7:4533" {
		t.Fatalf("redeeming the old code: %+v, %v", paired.LAN, err)
	}
	certificate, err := cfg.GetCertificate(nil)
	if err != nil {
		t.Fatal(err)
	}
	leaf, err := x509.ParseCertificate(certificate.Certificate[0])
	if err != nil || leaf.VerifyHostname("192.0.2.7") != nil {
		t.Fatalf("the certificate does not name the new address: %v", err)
	}
}

func TestLANCertificateHasIssuerForJVM(t *testing.T) {
	database, profiles := openDB(t)
	svc := New(database, profiles, Options{})
	t.Cleanup(func() { _ = svc.Close(context.Background()) })
	cfg, err := svc.EnableLAN(t.Context(), netip.MustParseAddrPort("127.0.0.1:8090"))
	if err != nil {
		t.Fatal(err)
	}
	certificate, err := cfg.GetCertificate(nil)
	if err != nil {
		t.Fatal(err)
	}
	leaf, err := x509.ParseCertificate(certificate.Certificate[0])
	if err != nil {
		t.Fatal(err)
	}
	if leaf.Issuer.String() == "" {
		t.Fatal("JVM certificate parsing rejects an empty issuer before pin verification")
	}
	// Desktop tests exercise the JVM parser and pin verifier against the real
	// issuer. Export only the public certificate and its expected SPKI pin.
	if dir := os.Getenv("ENZIGN_TEST_LAN_FIXTURE"); dir != "" {
		if err := os.WriteFile(filepath.Join(dir, "lan.der"), leaf.Raw, 0o600); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "lan.pin"), []byte(svc.lan.pin), 0o600); err != nil {
			t.Fatal(err)
		}
	}
}

// Codes that lead nowhere don't use up the limit.
func TestMovedCodesMakeRoom(t *testing.T) {
	database, profiles := openDB(t)
	svc := New(database, profiles, Options{})
	t.Cleanup(func() { _ = svc.Close(context.Background()) })
	if _, err := svc.EnableLAN(t.Context(), netip.MustParseAddrPort("192.0.2.1:4533")); err != nil {
		t.Fatal(err)
	}
	fill := func() {
		t.Helper()
		for range maxPairings {
			if _, err := svc.CreatePairing(asAdmin(t), "Owner", true, 0); err != nil {
				t.Fatal(err)
			}
		}
		if _, err := svc.CreatePairing(asAdmin(t), "Owner", true, 0); !errors.Is(err, ErrTooManyPairings) {
			t.Fatalf("over the limit: %v", err)
		}
	}
	fill()
	if err := svc.MoveHome(t.Context(), netip.MustParseAddrPort("192.0.2.2:4533")); err != nil {
		t.Fatal(err)
	}
	fill()
}

// Every code handed out while the address changes works.
func TestMoveHomeWhilePairing(t *testing.T) {
	database, profiles := openDB(t)
	svc := New(database, profiles, Options{})
	t.Cleanup(func() { _ = svc.Close(context.Background()) })
	if _, err := svc.EnableLAN(t.Context(), netip.MustParseAddrPort("192.0.2.1:4533")); err != nil {
		t.Fatal(err)
	}
	ctx := context.WithValue(t.Context(), pairingContext{}, pairingRequest{})
	for i := range 60 {
		var work sync.WaitGroup
		var p Pairing
		var err error
		work.Go(func() { p, err = svc.CreatePairing(asAdmin(t), "Owner", true, 0) })
		work.Go(func() {
			_ = svc.MoveHome(t.Context(), netip.AddrPortFrom(netip.AddrFrom4([4]byte{192, 0, 2, byte(2 + i)}), 4533))
		})
		work.Wait()
		if err != nil {
			t.Fatal(err)
		}
		link, err := url.Parse(p.Link)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := svc.Redeem(ctx, p.Code, "Phone", link.Query().Get("id")); err != nil {
			t.Fatal(err)
		}
	}
}
