package household

import (
	"bytes"
	"crypto/sha256"
	"errors"
	"path/filepath"
	"sync"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func newTestService(t *testing.T) *Service {
	t.Helper()
	database, err := db.Open(filepath.Join(t.TempDir(), "household.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	return New(database)
}

func TestStoreBootstrapIsAtomicAndOnlyStoresTokenHash(t *testing.T) {
	svc := newTestService(t)
	p, err := newProfile("Fixture Admin", apigen.Admin)
	if err != nil {
		t.Fatal(err)
	}
	wrongProfile, _, err := newCredential("unknown", "Fixture Device")
	if err != nil {
		t.Fatal(err)
	}
	if err := svc.store.bootstrap(t.Context(), p, wrongProfile, func() error {
		t.Error("bootstrap delivered a credential for a missing profile")
		return nil
	}); err == nil {
		t.Fatal("bootstrap created an administrator without a device")
	}
	profiles, err := listProfiles(t.Context(), svc.store.db)
	if err != nil || len(profiles) != 0 {
		t.Fatalf("profiles after failed bootstrap = %+v, %v", profiles, err)
	}

	token := bootstrapAdmin(t, svc)
	var digest []byte
	if err := svc.store.db.QueryRowContext(t.Context(), `SELECT token_hash FROM devices`).Scan(&digest); err != nil {
		t.Fatal(err)
	}
	want := sha256.Sum256([]byte(token))
	if !bytes.Equal(digest, want[:]) {
		t.Fatal("stored device credential is not the SHA-256 digest")
	}
	if err := svc.CreateFirstAdmin(t.Context(), "Second Admin", "Second Device", func(string) error {
		t.Error("second bootstrap delivered a credential")
		return nil
	}); err == nil {
		t.Fatal("bootstrap succeeded a second time")
	}
	onlyDevice(t, svc)
}

func TestStoreConcurrentAdminChangesKeepAnAdministrator(t *testing.T) {
	svc := newTestService(t)
	token := bootstrapAdmin(t, svc)
	first, err := svc.Authenticate(t.Context(), token)
	if err != nil {
		t.Fatal(err)
	}
	second, err := svc.createProfile(first.WithContext(t.Context()), apigen.CreateProfile{DisplayName: "Second Admin", Role: apigen.Admin})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := issueToken(t, svc, second.Id, "Second Device"); err != nil {
		t.Fatal(err)
	}

	var writers sync.WaitGroup
	start := make(chan struct{})
	results := make(chan error, 2)
	writers.Go(func() {
		<-start
		_, err := svc.store.db.ExecContext(t.Context(), `DELETE FROM profiles WHERE id = ?`, first.Id)
		results <- householdWriteError(err, "Profile")
	})
	writers.Go(func() {
		<-start
		_, err := svc.store.db.ExecContext(t.Context(), `UPDATE profiles SET role = 'member' WHERE id = ?`, second.Id)
		results <- householdWriteError(err, "Profile")
	})
	close(start)
	writers.Wait()
	close(results)
	var successes, conflicts int
	for err := range results {
		if err == nil {
			successes++
		} else if _, ok := errors.AsType[lastAdmin](err); ok {
			conflicts++
		} else {
			t.Fatal(err)
		}
	}
	if successes != 1 || conflicts != 1 {
		t.Fatalf("administrator mutations: %d successes, %d conflicts", successes, conflicts)
	}
}

func bootstrapAdmin(t *testing.T, svc *Service) string {
	t.Helper()
	var token string
	err := svc.CreateFirstAdmin(t.Context(), "Fixture Admin", " Fixture Device ", func(value string) error {
		token = value
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	return token
}
