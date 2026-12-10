package household

import (
	"errors"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestRevokedAdminCannotUseAnAuthenticatedRequestForOtherWrites(t *testing.T) {
	svc := newTestService(t)
	adminToken := bootstrapAdmin(t, svc)
	admin, err := svc.Authenticate(t.Context(), adminToken)
	if err != nil {
		t.Fatal(err)
	}
	adminCtx := admin.WithContext(t.Context())
	member, err := svc.createProfile(adminCtx, apigen.CreateProfile{DisplayName: "Fixture Member", Role: apigen.Member})
	if err != nil {
		t.Fatal(err)
	}
	memberToken, err := issueToken(t, svc, member.Id, "Fixture Member Device")
	if err != nil {
		t.Fatal(err)
	}
	replacementToken, err := issueToken(t, svc, admin.Id, "Replacement Admin Device")
	if err != nil {
		t.Fatal(err)
	}
	replacement, err := svc.Authenticate(t.Context(), replacementToken)
	if err != nil {
		t.Fatal(err)
	}
	adminDevice, _, _ := strings.Cut(adminToken, ".")
	if err := svc.revokeDevice(replacement.WithContext(t.Context()), adminDevice); err != nil {
		t.Fatal(err)
	}

	memberDevice, _, _ := strings.Cut(memberToken, ".")
	assertDenied := func(operation string, err error) {
		t.Helper()
		if _, denied := errors.AsType[AdminRequired](err); !denied {
			t.Errorf("%s with revoked credential = %v, want AdminRequired", operation, err)
		}
	}
	assertDenied("delete profile", svc.deleteProfile(adminCtx, member.Id))
	assertDenied("revoke device", svc.revokeDevice(adminCtx, memberDevice))
	assertDenied("start scan", svc.WithAdmin(adminCtx, func() error {
		t.Error("scan action executed with a revoked credential")
		return nil
	}))
	if _, err := svc.Authenticate(t.Context(), memberToken); err != nil {
		t.Fatal("the member credential was removed")
	}
}

// A credential the CLI failed to deliver must not exist, or it would count
// as a working admin device for the last-admin guard.
func TestIssueDeviceRollsBackWhenDeliveryFails(t *testing.T) {
	svc := newTestService(t)
	adminToken := bootstrapAdmin(t, svc)
	admin, err := svc.Authenticate(t.Context(), adminToken)
	if err != nil {
		t.Fatal(err)
	}
	err = svc.IssueDevice(t.Context(), admin.Id, "Undelivered", func(string) error { return errors.New("output closed") })
	if err == nil {
		t.Fatal("issue succeeded although delivery failed")
	}
	devices, err := listDevices(t.Context(), svc.store.db)
	if err != nil || len(devices) != 1 {
		t.Fatalf("devices after failed delivery = %d, %v; want only the setup device", len(devices), err)
	}
}

// A demoted admin's pending list request must not read as an admin.
func TestDemotedAdminCannotList(t *testing.T) {
	svc := newTestService(t)
	adminToken := bootstrapAdmin(t, svc)
	admin, err := svc.Authenticate(t.Context(), adminToken)
	if err != nil {
		t.Fatal(err)
	}
	adminCtx := admin.WithContext(t.Context())
	second, err := svc.createProfile(adminCtx, apigen.CreateProfile{DisplayName: "Second Admin", Role: apigen.Admin})
	if err != nil {
		t.Fatal(err)
	}
	secondToken, err := issueToken(t, svc, second.Id, "Second Admin Device")
	if err != nil {
		t.Fatal(err)
	}
	secondAdmin, err := svc.Authenticate(t.Context(), secondToken)
	if err != nil {
		t.Fatal(err)
	}
	member := apigen.Member
	if _, err := svc.updateProfile(secondAdmin.WithContext(t.Context()), admin.Id, apigen.UpdateProfile{Role: &member}); err != nil {
		t.Fatal(err)
	}
	h := NewHandlers(svc)
	if _, err := h.ListProfiles(adminCtx, apigen.ListProfilesRequestObject{}); !isAdminRequired(err) {
		t.Errorf("list profiles after demotion = %v, want AdminRequired", err)
	}
	if _, err := h.ListDevices(adminCtx, apigen.ListDevicesRequestObject{}); !isAdminRequired(err) {
		t.Errorf("list devices after demotion = %v, want AdminRequired", err)
	}
}

func isAdminRequired(err error) bool {
	_, ok := errors.AsType[AdminRequired](err)
	return ok
}
