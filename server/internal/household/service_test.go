package household

import (
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestProfileInput(t *testing.T) {
	svc := newTestService(t)
	admin, err := svc.Authenticate(t.Context(), bootstrapAdmin(t, svc))
	if err != nil {
		t.Fatal(err)
	}
	ctx := admin.WithContext(t.Context())
	for _, name := range []string{" ", "A\x00B", "name\nwith newline", strings.Repeat("界", 101)} {
		_, err := svc.createProfile(ctx, apigen.CreateProfile{DisplayName: name, Role: apigen.Member})
		if _, ok := errors.AsType[invalidInput](err); !ok {
			t.Errorf("create invalid profile name %q: %v", name, err)
		}
	}
	_, err = svc.createProfile(ctx, apigen.CreateProfile{DisplayName: "Fixture", Role: "owner"})
	if _, ok := errors.AsType[invalidInput](err); !ok {
		t.Errorf("created profile with invalid role: %v", err)
	}
	want := strings.Repeat("界", 100)
	p, err := svc.createProfile(ctx, apigen.CreateProfile{DisplayName: " " + want + " ", Role: apigen.Member})
	if err != nil || p.DisplayName != want || p.Role != apigen.Member || p.Id == "" {
		t.Fatalf("create profile = %+v, %v", p, err)
	}
	_, err = svc.updateProfile(ctx, p.Id, apigen.UpdateProfile{})
	if _, ok := errors.AsType[invalidInput](err); !ok {
		t.Errorf("empty profile update: %v", err)
	}
	name := "New Name"
	p, err = svc.updateProfile(ctx, p.Id, apigen.UpdateProfile{DisplayName: &name})
	if err != nil || p.DisplayName != name || p.Role != apigen.Member {
		t.Fatalf("rename profile = %+v, %v", p, err)
	}
}

func TestDeviceAuthenticationAndLastSeen(t *testing.T) {
	svc := newTestService(t)
	now := time.Date(2026, 12, 10, 12, 0, 0, 0, time.UTC)
	svc.now = func() time.Time { return now }
	token := bootstrapAdmin(t, svc)
	id, secret, _ := strings.Cut(token, ".")
	for _, invalid := range []string{"", "malformed", id + "." + strings.Repeat("A", len(secret)), "missing." + secret} {
		if _, ok := errors.AsType[InvalidCredential](authenticationError(t, svc, invalid)); !ok {
			t.Error("rejected token did not return InvalidCredential")
		}
	}
	before := onlyDevice(t, svc)
	if before.Id != id || before.Name != "Fixture Device" || before.LastSeenAt != nil || before.RevokedAt != nil {
		t.Fatalf("new device = %+v", before)
	}

	p, err := svc.Authenticate(t.Context(), token)
	if err != nil || p.Role != apigen.Admin || p.Id != before.ProfileId {
		t.Fatalf("authenticated profile = %+v, %v", p.Profile, err)
	}
	assertLastSeen(t, svc, id, now)
	now = now.Add(30 * time.Second)
	if err := authenticationError(t, svc, token); err != nil {
		t.Fatal(err)
	}
	assertLastSeen(t, svc, id, now.Add(-30*time.Second))
	now = now.Add(30 * time.Second)
	if err := authenticationError(t, svc, token); err != nil {
		t.Fatal(err)
	}
	assertLastSeen(t, svc, id, now)
	replacement, err := issueToken(t, svc, p.Id, "Replacement")
	if err != nil {
		t.Fatal(err)
	}
	admin, err := svc.Authenticate(t.Context(), replacement)
	if err != nil {
		t.Fatal(err)
	}
	ctx := admin.WithContext(t.Context())
	if err := svc.revokeDevice(ctx, id); err != nil {
		t.Fatal(err)
	}
	revokedAt := now
	now = now.Add(time.Hour)
	if err := svc.revokeDevice(ctx, id); err != nil {
		t.Fatal(err)
	}
	if _, ok := errors.AsType[InvalidCredential](authenticationError(t, svc, token)); !ok {
		t.Fatal("revoked device authenticated")
	}
	d := deviceByID(t, svc, id)
	if d.RevokedAt == nil || !d.RevokedAt.Equal(revokedAt) {
		t.Fatalf("revoked at = %v, want %v", d.RevokedAt, revokedAt)
	}
	assertLastSeen(t, svc, id, revokedAt)
}

func onlyDevice(t *testing.T, svc *Service) apigen.Device {
	t.Helper()
	devices, err := listDevices(t.Context(), svc.store.db)
	if err != nil || len(devices) != 1 {
		t.Fatalf("devices = %+v, %v", devices, err)
	}
	return devices[0]
}

func authenticationError(t *testing.T, svc *Service, token string) error {
	t.Helper()
	_, err := svc.Authenticate(t.Context(), token)
	return err
}

func assertLastSeen(t *testing.T, svc *Service, id string, want time.Time) {
	t.Helper()
	d := deviceByID(t, svc, id)
	if d.LastSeenAt == nil || !d.LastSeenAt.Equal(want) {
		t.Fatalf("last seen = %v, want %v", d.LastSeenAt, want)
	}
}

func deviceByID(t *testing.T, svc *Service, id string) apigen.Device {
	t.Helper()
	devices, err := svc.ListDevices(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	for _, device := range devices {
		if device.Id == id {
			return device
		}
	}
	t.Fatal("device missing")
	return apigen.Device{}
}
