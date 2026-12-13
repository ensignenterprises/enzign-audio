package remote

import (
	"context"
	"net/http"
	"testing"
	"time"

	"tailscale.com/types/key"
)

func pair(t *testing.T, svc *Service, profile string, phone key.NodePrivate) PairedDevice {
	t.Helper()
	p, err := svc.CreatePairing(asAdmin(t), profile, false, 0)
	if err != nil {
		t.Fatal(err)
	}
	paired, status := redeem(t, tunnel(t, p.Address, phone), p.Code, "Phone")
	if status != http.StatusOK || paired.Approved {
		t.Fatalf("redeem status %d, approved %v", status, paired.Approved)
	}
	if err := svc.Approve(asAdmin(t), paired.ID); err != nil {
		t.Fatal(err)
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
