package db

import (
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// A crash mid-migration leaves a marker. The next start, even by the old
// version, rolls back to the marked snapshot before doing anything else.
func TestOpenRollsBackAnInterruptedMigration(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	dir := backupDir(path)

	pool, err := sql.Open("sqlite", fileURI(path, nil))
	if err != nil {
		t.Fatal(err)
	}
	snapshot, err := snapshotBeforeMigration(t.Context(), pool, dir, 1, 3)
	if err != nil {
		t.Fatal(err)
	}
	if err := markPending(dir, snapshot); err != nil {
		t.Fatal(err)
	}
	// The interrupted upgrade got partway before the crash.
	if _, err := pool.ExecContext(t.Context(), "UPDATE server_meta SET value = 'partial' WHERE key = 'test'"); err != nil {
		t.Fatal(err)
	}
	if err := pool.Close(); err != nil {
		t.Fatal(err)
	}

	checkState(t, openWithMigrations(t, path, old), 1, "before")
	for _, gone := range []string{filepath.Join(dir, pendingMarker), snapshot} {
		if _, err := os.Stat(gone); !errors.Is(err, os.ErrNotExist) {
			t.Errorf("%s still present after recovery: %v", filepath.Base(gone), err)
		}
	}
}

func TestOpenRefusesAMarkerWithoutItsSnapshot(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	dir := backupDir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := markPending(dir, "enzign-audio-pre-20261210T000000.000000000Z-v1-to-v2.db"); err != nil {
		t.Fatal(err)
	}
	database, err := open(path, old)
	if err == nil {
		_ = database.Close()
		t.Fatal("opened a database with an unrecoverable interrupted migration")
	}
	if !strings.Contains(err.Error(), "interrupted migration") {
		t.Fatalf("unexpected error: %v", err)
	}
}

func TestRestoreRefusesADirectoryTarget(t *testing.T) {
	old, upgraded := testMigrations(t)
	path := seedVersionOne(t, old)
	if err := openWithMigrations(t, path, upgraded).Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, _ := filepath.Glob(filepath.Join(backupDir(path), "*-v1-to-v2.db"))
	if len(snapshots) != 1 {
		t.Fatalf("snapshots = %v", snapshots)
	}
	dataDir := filepath.Dir(path)
	if err := Restore(snapshots[0], dataDir); err == nil {
		t.Fatal("restore replaced a directory")
	}
	if info, err := os.Stat(dataDir); err != nil || !info.IsDir() {
		t.Fatalf("data directory after refused restore: %v, %v", info, err)
	}
}
