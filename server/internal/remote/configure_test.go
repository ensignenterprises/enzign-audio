package remote

import (
	"errors"
	"net/http"
	"testing"
	"time"

	"tailscale.com/types/key"
)

// eventually waits for the background start after a switch.
func eventually(t *testing.T, what string, ok func() bool) {
	t.Helper()
	for deadline := time.Now().Add(20 * time.Second); !ok(); time.Sleep(20 * time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatalf("timed out waiting for %s", what)
		}
	}
}

func TestConfigureSwitchesRemoteAccess(t *testing.T) {
	database, profiles := openDB(t)
	relay := startRelay(t)
	svc := startService(t, database, profiles, Options{Enabled: true, Region: relay})
	phone := key.NewNode()
	pair(t, svc, "Owner", phone)
	addr := svc.currentNode().addr
	client := tunnel(t, addr, phone)
	if _, err := whoami(t.Context(), client); err != nil {
		t.Fatal(err)
	}
	open, err := svc.CreatePairing(asAdmin(t), "Owner", false, 0)
	if err != nil {
		t.Fatal(err)
	}

	if err := svc.Configure(t.Context(), false, relay); err != nil {
		t.Fatal(err)
	}
	if svc.currentNode() != nil || len(svc.sessions) != 0 {
		t.Fatal("tailcat still runs after turning remote access off")
	}
	mustNotConnect(t, addr, phone)
	mustNotConnect(t, open.Address, key.NewNode())
	if _, err := svc.ensureNode(t.Context()); !errors.Is(err, ErrUnavailable) {
		t.Fatalf("starting while off: %v", err)
	}
	if devices, err := svc.List(asAdmin(t)); err != nil || len(devices) != 1 {
		t.Fatalf("turning it off changed the pairings: %v, %v", devices, err)
	}

	// Turned on again, the phone finds the same address.
	if err := svc.Configure(t.Context(), true, relay); err != nil {
		t.Fatal(err)
	}
	eventually(t, "remote access", func() bool { return svc.currentNode() != nil })
	if again := svc.currentNode().addr; again != addr {
		t.Fatal("the address changed on the same relay")
	}
	if _, err := whoami(t.Context(), tunnel(t, addr, phone)); err != nil {
		t.Fatalf("after turning it on again: %v", err)
	}

	// Another relay works at once for new codes.
	if err := svc.Configure(t.Context(), true, startRelay(t)); err != nil {
		t.Fatal(err)
	}
	pair(t, svc, "Member", key.NewNode())
	if svc.currentNode().addr == addr {
		t.Fatal("the address does not name the new relay")
	}
}

func TestConfigureAfterCloseStartsNothing(t *testing.T) {
	database, profiles := openDB(t)
	svc := startService(t, database, profiles, Options{})
	if err := svc.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	if err := svc.Configure(t.Context(), true, nil); !errors.Is(err, ErrUnavailable) || svc.enabled() {
		t.Fatalf("configure after close: %v", err)
	}
}

// Home-only codes don't use tailcat, so a switch leaves them open.
func TestConfigureKeepsHomeCodes(t *testing.T) {
	database, profiles := openDB(t)
	svc := New(database, profiles, Options{})
	t.Cleanup(func() { _ = svc.Close(t.Context()) })
	svc.lan = lanEndpoint{address: "https://127.0.0.1:1", pin: "pin"}
	if err := svc.Serve(t.Context(), http.NotFoundHandler()); err != nil {
		t.Fatal(err)
	}
	if _, err := svc.CreatePairing(asAdmin(t), "Owner", true, 0); err != nil {
		t.Fatal(err)
	}
	if err := svc.Configure(t.Context(), false, nil); err != nil || len(svc.sessions) != 1 {
		t.Fatalf("sessions = %d, %v", len(svc.sessions), err)
	}
}
