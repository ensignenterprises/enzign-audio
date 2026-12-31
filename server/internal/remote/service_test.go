package remote

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"tailscale.com/envknob"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
)

func TestAdminRequired(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{Enabled: true})
	for name, c := range map[string]caller.Caller{
		"anonymous": {},
		"member":    {Kind: caller.Device, DeviceID: "d", ProfileID: "member-id"},
	} {
		ctx := caller.With(t.Context(), c)
		if _, err := svc.List(ctx); !errors.Is(err, ErrAdminRequired) {
			t.Errorf("%s List: %v", name, err)
		}
		if err := svc.Revoke(ctx, "d"); !errors.Is(err, ErrAdminRequired) {
			t.Errorf("%s Revoke: %v", name, err)
		}
		if _, err := svc.CreatePairing(ctx, "owner", false, 0); !errors.Is(err, ErrAdminRequired) {
			t.Errorf("%s CreatePairing: %v", name, err)
		}
		if err := svc.Approve(ctx, "d"); !errors.Is(err, ErrAdminRequired) {
			t.Errorf("%s Approve: %v", name, err)
		}
	}
	admin := caller.With(t.Context(), caller.Caller{Kind: caller.Device, ProfileID: "owner-id", Admin: true})
	if devices, err := svc.List(admin); err != nil || len(devices) != 0 {
		t.Fatalf("admin device List = %+v, %v", devices, err)
	}
}

// These checks fail before tailcat starts, so they need no relay.
func TestPairingRefusedBeforeStartingTailcat(t *testing.T) {
	database, profiles := openDB(t)
	off := startService(t, database, profiles, Options{Enabled: false})
	if _, err := off.CreatePairing(asAdmin(t), "owner", false, 0); !errors.Is(err, ErrLANUnavailable) {
		t.Fatalf("pairing with remote access off: %v", err)
	}
	on := startService(t, database, profiles, Options{Enabled: true})
	if _, err := on.CreatePairing(asAdmin(t), "nobody", false, 0); !errors.Is(err, ErrProfileNotFound) {
		t.Fatalf("pairing for an unknown profile: %v", err)
	}
	for _, tc := range []struct {
		homeOnly bool
		validFor time.Duration
	}{
		{true, time.Hour},           // home-only codes always last five minutes
		{false, time.Minute},        // shorter than the default
		{false, 25 * time.Hour},     // longer than a pending device may wait
		{false, -5 * time.Minute},   // negative
		{true, MaxRemotePairingTTL}, // home-only again, at the remote maximum
	} {
		if _, err := on.CreatePairing(asAdmin(t), "owner", tc.homeOnly, tc.validFor); !errors.Is(err, ErrInvalidLifetime) {
			t.Errorf("CreatePairing(homeOnly %v, %v): %v", tc.homeOnly, tc.validFor, err)
		}
	}
	if _, err := off.CreatePairing(asAdmin(t), "owner", false, time.Hour); !errors.Is(err, ErrInvalidLifetime) {
		t.Fatalf("long code with remote access off: %v", err)
	}
	if off.currentNode() != nil || on.currentNode() != nil {
		t.Fatal("a refused pairing started tailcat")
	}
	if _, err := on.Redeem(asAdmin(t), "code", "Phone", ""); !errors.Is(err, ErrNotPairingAddress) {
		t.Fatalf("redeem outside a pairing address: %v", err)
	}
}

func TestRemoteOffDoesNotStartWithPairedDevices(t *testing.T) {
	database, profiles := openDB(t)
	if _, err := (store{db: database}).insertDevice(t.Context(), "owner-id", key.NewNode().Public(), "Phone", nil, true, ""); err != nil {
		t.Fatal(err)
	}
	svc := startService(t, database, profiles, Options{Enabled: false})
	time.Sleep(100 * time.Millisecond)
	if svc.currentNode() != nil {
		t.Fatal("remote access started while turned off")
	}
}

func TestDeviceNames(t *testing.T) {
	for _, tc := range []struct {
		in, want string
		ok       bool
	}{
		{"  Living Room Speaker\t", "Living Room Speaker", true},
		{strings.Repeat("猫", 64), strings.Repeat("猫", 64), true},
		{"", "", false},
		{" 　 ", "", false},
		{strings.Repeat("猫", 65), "", false},
		{"Phone\x1b[2J", "", false},
		{"Phone\nTwo", "", false},
		{"bad\xff", "", false},
	} {
		got, ok := normalizeDeviceName(tc.in)
		if ok != tc.ok || (ok && got != tc.want) {
			t.Errorf("normalizeDeviceName(%q) = %q, %v", tc.in, got, ok)
		}
	}
}

func TestPairingCodeUse(t *testing.T) {
	fresh := func() *session { return &session{code: newCode(), expires: time.Now().Add(time.Minute)} }

	sess := fresh()
	if sess.consume("wrong") || !sess.consume(sess.code) || sess.consume(sess.code) {
		t.Fatal("a code must work once, after a wrong guess")
	}

	sess = fresh()
	for range maxCodeFailures {
		sess.consume("wrong")
	}
	if !sess.lockedOut() || sess.consume(sess.code) {
		t.Fatal("too many wrong guesses must lock the code")
	}

	sess = fresh()
	sess.expires = time.Now().Add(-time.Second)
	if sess.consume(sess.code) {
		t.Fatal("an expired code worked")
	}

	if a, b := newCode(), newCode(); a == b || len(a) != 26 {
		t.Fatalf("codes %q and %q", a, b)
	}
}

func TestStore(t *testing.T) {
	database, _ := openDB(t)
	s := store{db: database}
	ctx := t.Context()

	first, err := s.identity(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if first.region != nil {
		t.Fatal("a new identity has a relay region")
	}
	if err := s.saveRegion(ctx, &tailcfg.DERPRegion{RegionID: 7, RegionCode: "first"}); err != nil {
		t.Fatal(err)
	}
	if err := s.saveRegion(ctx, &tailcfg.DERPRegion{RegionID: 8, RegionCode: "second"}); err != nil {
		t.Fatal(err)
	}
	again, err := s.identity(ctx)
	if err != nil || !again.key.Equal(first.key) || !again.psk.Equal(first.psk) ||
		again.region == nil || again.region.RegionID != 7 || again.region.RegionCode != "first" {
		t.Fatalf("identity changed: %v", err)
	}

	phone := key.NewNode().Public()
	dev, err := s.insertDevice(ctx, "owner-id", phone, "Phone", nil, true, "")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.insertDevice(ctx, "member-id", phone, "Phone", nil, true, ""); !errors.Is(err, ErrAlreadyPaired) {
		t.Fatalf("pairing a key twice: %v", err)
	}
	if _, err := s.insertDevice(ctx, "gone-id", key.NewNode().Public(), "Phone", nil, true, ""); !errors.Is(err, ErrProfileNotFound) {
		t.Fatalf("pairing for a missing profile: %v", err)
	}
	if got, err := s.deviceByKey(ctx, phone); err != nil || got.ID != dev.ID {
		t.Fatalf("deviceByKey = %+v, %v", got, err)
	}
	if k, err := s.deleteDevice(ctx, dev.ID); err != nil || k != phone {
		t.Fatalf("deleteDevice = %v, %v", k, err)
	}
	if _, err := s.deviceByKey(ctx, phone); !errors.Is(err, ErrDeviceNotFound) {
		t.Fatalf("deleted device still found: %v", err)
	}

	// Deleting a profile removes its devices.
	if _, err := s.insertDevice(ctx, "member-id", phone, "Tablet", nil, true, ""); err != nil {
		t.Fatal(err)
	}
	if _, err := database.ExecContext(ctx, `DELETE FROM profiles WHERE id = 'member-id'`); err != nil {
		t.Fatal(err)
	}
	if devices, err := s.listDevices(ctx, time.Now()); err != nil || len(devices) != 0 {
		t.Fatalf("devices after deleting their profile = %+v, %v", devices, err)
	}
}

func TestPairingLimitAndClose(t *testing.T) {
	database, profiles := openDB(t)
	svc := New(database, profiles, Options{Enabled: true, Region: startRelay(t)})
	if err := svc.Serve(t.Context(), testAPI(svc)); err != nil {
		t.Fatal(err)
	}
	for range maxPairings {
		if _, err := svc.CreatePairing(asAdmin(t), "owner", false, 0); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := svc.CreatePairing(asAdmin(t), "owner", false, 0); !errors.Is(err, ErrTooManyPairings) {
		t.Fatalf("pairing past the limit: %v", err)
	}
	if err := svc.Close(context.Background()); err != nil {
		t.Fatal(err)
	}
	if _, err := svc.CreatePairing(asAdmin(t), "owner", false, 0); !errors.Is(err, ErrUnavailable) {
		t.Fatalf("pairing after Close: %v", err)
	}
}

func TestGrantsCancelRevokedDevices(t *testing.T) {
	var g grants
	first, releaseFirst := g.acquire("phone")
	second, releaseSecond := g.acquire("phone")
	other, releaseOther := g.acquire("tablet")
	defer releaseOther()
	g.revoke("phone")
	if first.Err() == nil || second.Err() == nil {
		t.Fatal("revoking left a request running")
	}
	if other.Err() != nil {
		t.Fatal("revoking one device canceled another")
	}
	releaseFirst()
	releaseSecond()
	// A request authenticated just before the revoke, but registered after it.
	if late, release := g.acquire("phone"); late.Err() == nil {
		release()
		t.Fatal("a revoked device got a live request")
	}
	if ctx, release := g.acquire("tablet"); ctx.Err() != nil {
		t.Fatal("an unrevoked device was refused")
	} else {
		release()
	}
}

func TestExpiryWaitsForARedeemedCode(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{Enabled: true})
	sess := &session{code: newCode(), expires: time.Now().Add(time.Minute)}
	if !sess.consume(sess.code) {
		t.Fatal("code not accepted")
	}
	svc.endSessionSoon(sess)
	svc.expireSession(sess)
	sess.mu.Lock()
	closed := sess.closed
	sess.mu.Unlock()
	if closed {
		t.Fatal("expiry closed a session whose redemption is still answering")
	}
}

func TestUnsafeDebugOverridesBlockRemoteAccess(t *testing.T) {
	for name, value := range map[string]string{
		"TS_DEBUG_ADDR":          "true",
		"TS_DEBUG_USE_DERP_ADDR": "127.0.0.1",
		"TS_DEBUG_USE_DERP_HTTP": "true",
	} {
		t.Run(name, func(t *testing.T) {
			database, profiles := openDB(t)
			svc := startService(t, database, profiles, Options{Enabled: true, Region: startRelay(t)})
			envknob.Setenv(name, value)
			t.Cleanup(func() { envknob.Setenv(name, "") })
			if _, err := svc.CreatePairing(asAdmin(t), "owner", false, 0); !errors.Is(err, ErrUnavailable) || !strings.Contains(err.Error(), name) {
				t.Fatalf("pairing with %s set: %v", name, err)
			}
		})
	}
}

// Revoking cancels an in-flight request's context before Revoke returns, so
// a handler checking ctx.Err() afterwards never acts for the revoked device.
func TestRevokeCancelsRequestsSynchronously(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{Enabled: true})
	phone := key.NewNode().Public()
	dev, err := svc.store.insertDevice(t.Context(), "owner-id", phone, "Phone", nil, true, "")
	if err != nil {
		t.Fatal(err)
	}
	inside, proceed, done := make(chan context.Context), make(chan struct{}), make(chan error, 1)
	h := svc.authenticate(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		inside <- r.Context()
		<-proceed
		done <- r.Context().Err()
	}), svc.tailcatDevice, "")
	req := httptest.NewRequestWithContext(context.WithValue(t.Context(), peerKeyContext{}, phone), http.MethodGet, "/", nil)
	go h.ServeHTTP(httptest.NewRecorder(), req)
	ctx := <-inside
	if caller.From(ctx).DeviceID != dev.ID {
		t.Fatal("request lost its caller")
	}
	if err := svc.Revoke(asAdmin(t), dev.ID); err != nil {
		t.Fatal(err)
	}
	close(proceed)
	if err := <-done; err == nil {
		t.Fatal("request still live right after Revoke returned")
	}
}

func TestExpiryWaitsForAConsumedCode(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{Enabled: true})
	sess := &session{code: newCode(), expires: time.Now().Add(time.Minute)}
	if !sess.consume(sess.code) {
		t.Fatal("code not accepted")
	}
	svc.expireSession(sess) // fires before the redemption schedules its end
	if sess.closed {
		t.Fatal("expiry closed a session whose redemption is still answering")
	}
}
