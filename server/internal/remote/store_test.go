package remote

import (
	"errors"
	"regexp"
	"testing"
	"time"

	"tailscale.com/types/key"
)

func TestPendingDevicesExpireAndFreeTheirKey(t *testing.T) {
	database, _ := openDB(t)
	s := store{db: database}
	ctx := t.Context()
	phone := key.NewNode().Public()
	digest := [32]byte{1}

	pending, err := s.insertDevice(ctx, "member-id", phone, "Friend", digest[:], false, "")
	if err != nil || pending.Approved {
		t.Fatalf("insert pending = %+v, %v", pending, err)
	}
	if d, err := s.deviceByKey(ctx, phone); err != nil || d.Approved || d.Key != phone {
		t.Fatalf("pending by key = %+v, %v", d, err)
	}
	if d, err := s.deviceByDigest(ctx, digest); err != nil || d.Approved {
		t.Fatalf("pending by digest = %+v, %v", d, err)
	}

	// Older than PendingTTL, the request disappears everywhere.
	expired := time.Now().Add(-PendingTTL - time.Minute).UnixMilli()
	if _, err := database.ExecContext(ctx, `UPDATE devices SET paired_at_ms = ? WHERE id = ?`, expired, pending.ID); err != nil {
		t.Fatal(err)
	}
	if devices, err := s.listDevices(ctx, time.Now()); err != nil || len(devices) != 0 {
		t.Fatalf("expired request listed: %+v, %v", devices, err)
	}
	if _, err := s.deviceByKey(ctx, phone); !errors.Is(err, ErrDeviceNotFound) {
		t.Fatalf("expired request by key: %v", err)
	}
	if _, err := s.deviceByDigest(ctx, digest); !errors.Is(err, ErrDeviceNotFound) {
		t.Fatalf("expired request by digest: %v", err)
	}
	if err := s.approveDevice(ctx, pending.ID, time.Now()); !errors.Is(err, ErrDeviceNotFound) {
		t.Fatalf("approved an expired request: %v", err)
	}

	// The same phone can redeem a new code, which replaces the old row.
	again, err := s.insertDevice(ctx, "member-id", phone, "Friend", nil, false, "")
	if err != nil {
		t.Fatalf("re-pairing after expiry: %v", err)
	}
	if err := s.approveDevice(ctx, again.ID, time.Now()); err != nil {
		t.Fatal(err)
	}
	if d, err := s.deviceByKey(ctx, phone); err != nil || !d.Approved || d.ID != again.ID {
		t.Fatalf("approved device = %+v, %v", d, err)
	}

	// Approval does not expire.
	if _, err := database.ExecContext(ctx, `UPDATE devices SET paired_at_ms = ? WHERE id = ?`, expired, again.ID); err != nil {
		t.Fatal(err)
	}
	if err := s.deleteExpired(ctx, time.Now()); err != nil {
		t.Fatal(err)
	}
	if d, err := s.deviceByKey(ctx, phone); err != nil || !d.Approved {
		t.Fatalf("approved device after expiry sweep = %+v, %v", d, err)
	}
	if err := s.approveDevice(ctx, "missing", time.Now()); !errors.Is(err, ErrDeviceNotFound) {
		t.Fatalf("approve unknown device: %v", err)
	}
}

func TestFingerprint(t *testing.T) {
	k := key.NewNode().Public()
	f := Fingerprint(k)
	if !regexp.MustCompile(`^[A-Z2-7]{4}(-[A-Z2-7]{4}){3}$`).MatchString(f) || f != Fingerprint(k) {
		t.Fatalf("Fingerprint = %q", f)
	}
	if Fingerprint(key.NewNode().Public()) == f || Fingerprint(key.NodePublic{}) != "" {
		t.Fatal("fingerprints must differ per key and be empty for no key")
	}
}
