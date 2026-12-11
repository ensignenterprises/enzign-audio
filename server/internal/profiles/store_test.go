package profiles

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func openService(t *testing.T) (*Service, *db.DB) {
	t.Helper()
	database, err := db.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	return New(database), database
}

func createProfile(t *testing.T, service *Service, name string, role Role) Profile {
	t.Helper()
	p, err := service.Create(t.Context(), name, role)
	if err != nil {
		t.Fatal(err)
	}
	return p
}

func TestProfileLifecycle(t *testing.T) {
	service, database := openService(t)
	ctx := t.Context()
	if got, err := service.List(ctx); len(got) != 0 || err != nil {
		t.Fatalf("fresh profiles = %+v, %v", got, err)
	}
	if _, err := service.Create(ctx, "Test Member", Member); !errors.Is(err, ErrAdminRequired) {
		t.Fatalf("first profile as member: %v, want ErrAdminRequired", err)
	}
	admin := createProfile(t, service, "\tStraße\u3000", Admin)
	member := createProfile(t, service, strings.Repeat("猫", 64), Member)
	if admin.ID == "" || member.ID == "" || admin.ID == member.ID || admin.DisplayName != "Straße" ||
		admin.Role != Admin || admin.CreatedAt.IsZero() || !admin.UpdatedAt.Equal(admin.CreatedAt) {
		t.Fatalf("created profiles: admin %+v, member %+v", admin, member)
	}
	if got, err := service.Get(ctx, admin.ID); err != nil || got != admin {
		t.Fatalf("Get = %+v, %v, want %+v", got, err, admin)
	}
	if _, err := service.Create(ctx, "STRASSE", Member); !errors.Is(err, ErrDuplicateName) {
		t.Fatalf("case-folded duplicate create: %v, want ErrDuplicateName", err)
	}
	if _, err := service.Rename(ctx, member.ID, " Strasse "); !errors.Is(err, ErrDuplicateName) {
		t.Fatalf("case-folded duplicate rename: %v, want ErrDuplicateName", err)
	}

	// Backdate the timestamps so the test need not wait for the clock to tick.
	before := time.Date(2000, time.January, 1, 0, 0, 0, 0, time.UTC)
	if _, err := database.ExecContext(ctx, `UPDATE profiles SET created_at_ms = ?, updated_at_ms = ?`,
		before.UnixMilli(), before.UnixMilli()); err != nil {
		t.Fatal(err)
	}
	renamed, err := service.Rename(ctx, admin.ID, " STRASSE ")
	if err != nil || renamed.ID != admin.ID || renamed.DisplayName != "STRASSE" ||
		!renamed.CreatedAt.Equal(before) || !renamed.UpdatedAt.After(before) {
		t.Fatalf("case-only rename = %+v, %v", renamed, err)
	}
	promoted, err := service.SetRole(ctx, member.ID, Admin)
	if err != nil || promoted.Role != Admin || promoted.DisplayName != member.DisplayName ||
		!promoted.CreatedAt.Equal(before) || !promoted.UpdatedAt.After(before) {
		t.Fatalf("promotion = %+v, %v", promoted, err)
	}
	demoted, err := service.SetRole(ctx, admin.ID, Member)
	if err != nil || demoted.Role != Member {
		t.Fatalf("demotion = %+v, %v", demoted, err)
	}
	if err := service.Delete(ctx, admin.ID); err != nil {
		t.Fatal(err)
	}
	if got, err := service.List(ctx); err != nil || len(got) != 1 || got[0] != promoted {
		t.Fatalf("remaining profiles = %+v, %v, want only %+v", got, err, promoted)
	}
	if _, err := service.Get(ctx, admin.ID); !errors.Is(err, ErrNotFound) {
		t.Errorf("get deleted profile: %v, want ErrNotFound", err)
	}
	if _, err := service.Rename(ctx, admin.ID, "Test Profile"); !errors.Is(err, ErrNotFound) {
		t.Errorf("rename deleted profile: %v, want ErrNotFound", err)
	}
	if _, err := service.SetRole(ctx, admin.ID, Member); !errors.Is(err, ErrNotFound) {
		t.Errorf("change role of deleted profile: %v, want ErrNotFound", err)
	}
	if err := service.Delete(ctx, admin.ID); !errors.Is(err, ErrNotFound) {
		t.Errorf("delete deleted profile: %v, want ErrNotFound", err)
	}
}

func TestProtectLastAdmin(t *testing.T) {
	service, _ := openService(t)
	ctx := t.Context()
	admin := createProfile(t, service, "Test Admin", Admin)
	createProfile(t, service, "Test Member", Member)
	if _, err := service.SetRole(ctx, admin.ID, Member); !errors.Is(err, ErrLastAdmin) {
		t.Errorf("demote last admin: %v, want ErrLastAdmin", err)
	}
	if err := service.Delete(ctx, admin.ID); !errors.Is(err, ErrLastAdmin) {
		t.Errorf("delete last admin: %v, want ErrLastAdmin", err)
	}
	if got, err := service.Get(ctx, admin.ID); err != nil || got != admin {
		t.Fatalf("last admin changed: %+v, %v", got, err)
	}
}

func TestConcurrentAdminRemoval(t *testing.T) {
	type remove func(*Service, context.Context, string) error
	demote := func(s *Service, ctx context.Context, id string) error {
		_, err := s.SetRole(ctx, id, Member)
		return err
	}
	for _, tc := range []struct {
		name   string
		remove [2]remove
	}{
		{"delete both", [2]remove{(*Service).Delete, (*Service).Delete}},
		{"demote both", [2]remove{demote, demote}},
		{"delete and demote", [2]remove{(*Service).Delete, demote}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			first, database := openService(t)
			second := New(database)
			admins := [2]Profile{
				createProfile(t, first, "Test Admin One", Admin),
				createProfile(t, first, "Test Admin Two", Admin),
			}
			ctx := t.Context()
			start, results := make(chan struct{}), make(chan error, 2)
			for i, service := range [2]*Service{first, second} {
				go func() {
					<-start
					results <- tc.remove[i](service, ctx, admins[i].ID)
				}()
			}
			close(start)
			a, b := <-results, <-results
			if a == nil {
				a, b = b, a
			}
			if !errors.Is(a, ErrLastAdmin) || b != nil {
				t.Fatalf("concurrent changes: %v, %v, want ErrLastAdmin and one success", a, b)
			}
			got, err := first.List(ctx)
			if err != nil {
				t.Fatal(err)
			}
			adminsLeft := 0
			for _, p := range got {
				if p.Role == Admin {
					adminsLeft++
				}
			}
			if adminsLeft != 1 {
				t.Fatalf("profiles after concurrent changes = %+v, want one admin", got)
			}
		})
	}
}

func TestConcurrentEnsureOwner(t *testing.T) {
	service, database := openService(t)
	ctx := t.Context()
	if err := service.EnsureOwner(ctx, "\t"); !errors.Is(err, ErrInvalidName) {
		t.Fatalf("invalid first owner name: %v, want ErrInvalidName", err)
	}
	const attempts = 8
	start, results := make(chan struct{}), make(chan error, attempts)
	for i := range attempts {
		go func() {
			<-start
			results <- New(database).EnsureOwner(ctx, fmt.Sprintf(" Test Owner %d ", i))
		}()
	}
	close(start)
	for range attempts {
		if err := <-results; err != nil {
			t.Errorf("EnsureOwner: %v", err)
		}
	}
	got, err := service.List(ctx)
	if err != nil || len(got) != 1 || got[0].Role != Admin || !strings.HasPrefix(got[0].DisplayName, "Test Owner ") {
		t.Fatalf("profiles after concurrent bootstrap = %+v, %v", got, err)
	}
	if err := service.EnsureOwner(ctx, "Unused Name"); err != nil {
		t.Fatal(err)
	}
	if again, err := service.List(ctx); err != nil || len(again) != 1 || again[0] != got[0] {
		t.Fatalf("profiles after repeated bootstrap = %+v, %v, want %+v", again, err, got)
	}
}

func TestFindByNameIgnoresCaseAndSpelling(t *testing.T) {
	service, _ := openService(t)
	want := createProfile(t, service, "Ǆemal Café", Admin)
	for _, name := range []string{"Ǆemal Café", " ǆemal CAFÉ ", "ǅEMAL café", "ǆemal cafe\u0301"} {
		got, err := service.FindByName(t.Context(), name)
		if err != nil || got.ID != want.ID {
			t.Errorf("FindByName(%q) = %+v, %v; want %s", name, got, err, want.ID)
		}
	}
	for _, name := range []string{"Other", "", "\xff"} {
		if _, err := service.FindByName(t.Context(), name); !errors.Is(err, ErrNotFound) {
			t.Errorf("FindByName(%q) = %v, want ErrNotFound", name, err)
		}
	}
}
