package profiles

import (
	"context"
	"errors"
	"testing"
)

type fakeDevices struct{ revoked []string }

func (f *fakeDevices) RevokeProfile(_ context.Context, id string) error {
	f.revoked = append(f.revoked, id)
	return nil
}

func TestDeleteWithDevicesRevokesFirst(t *testing.T) {
	service, _ := openService(t)
	owner := createProfile(t, service, "Test Owner", Admin)
	member := createProfile(t, service, "Test Member", Member)
	devices := &fakeDevices{}

	if err := service.DeleteWithDevices(t.Context(), owner.ID, devices); !errors.Is(err, ErrLastAdmin) {
		t.Fatalf("delete last admin: %v, want ErrLastAdmin", err)
	}
	if err := service.DeleteWithDevices(t.Context(), "missing", devices); !errors.Is(err, ErrNotFound) {
		t.Fatalf("delete missing: %v, want ErrNotFound", err)
	}
	if len(devices.revoked) != 0 {
		t.Fatalf("refused deletes revoked devices: %v", devices.revoked)
	}
	if err := service.DeleteWithDevices(t.Context(), member.ID, devices); err != nil {
		t.Fatal(err)
	}
	if len(devices.revoked) != 1 || devices.revoked[0] != member.ID {
		t.Fatalf("revoked = %v, want the member", devices.revoked)
	}
	if _, err := service.Get(t.Context(), member.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("member after delete: %v", err)
	}
}
