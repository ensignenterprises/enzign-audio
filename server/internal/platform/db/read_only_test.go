package db

import (
	"strings"
	"testing"
)

// Inspecting a database must never migrate it: an older installation would
// then refuse to start.
func TestOpenReadOnlyRefusesAnOlderSchemaWithoutMigrating(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	// The embedded migrations are newer than the seeded version 1.
	database, err := OpenReadOnly(path)
	if err == nil {
		_ = database.Close()
		t.Fatal("opened an older schema for inspection")
	}
	if !strings.Contains(err.Error(), "does not match") {
		t.Fatalf("unexpected error: %v", err)
	}
	checkState(t, openWithMigrations(t, path, old), 1, "before")
}

// A current WAL database with the server stopped opens read-only.
func TestOpenReadOnlyReadsACurrentDatabase(t *testing.T) {
	path := t.TempDir() + "/enzign-audio.db"
	database, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	ro, err := OpenReadOnly(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = ro.Close() }()
	if err := ro.Check(t.Context()); err != nil {
		t.Fatal(err)
	}
	if _, err := ro.ExecContext(t.Context(), "INSERT INTO server_meta VALUES ('k', 'v')"); err == nil {
		t.Fatal("read-only database accepted a write")
	}
}
