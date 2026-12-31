package remote

import (
	"errors"
	"net/http"
	"sync"
	"testing"
	"time"

	"tailscale.com/tailcfg"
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

// Switching, pairing and closing at once leaves nothing running.
func TestConfigureWhilePairing(t *testing.T) {
	database, profiles := openDB(t)
	relays := []*tailcfg.DERPRegion{startRelay(t), startRelay(t)}
	svc := startService(t, database, profiles, Options{Enabled: true, Region: relays[0]})
	pair(t, svc, "Owner", key.NewNode())
	var work sync.WaitGroup
	for i := range 6 {
		work.Go(func() { _ = svc.Configure(t.Context(), i%3 != 2, relays[i%2]) })
		work.Go(func() { _, _ = svc.CreatePairing(asAdmin(t), "Owner", false, 0) })
	}
	work.Wait()
	if err := svc.Configure(t.Context(), true, relays[1]); err != nil {
		t.Fatal(err)
	}
	// Whatever the order was, the last settings are the ones in use.
	paired := pair(t, svc, "Member", key.NewNode())
	if n := svc.currentNode(); n == nil || n.region != relays[1] || paired.ServerAddress != n.addr {
		t.Fatal("the last relay is not in use")
	}
	last := svc.currentNode()
	work.Go(func() { _ = svc.Configure(t.Context(), true, relays[0]) })
	if err := svc.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	work.Wait()
	select {
	case <-last.served:
	default:
		t.Fatal("a listener outlived the service")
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
