package db

import (
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

// interruptMigration leaves the state a crash mid-upgrade would: a recorded
// rollback point and a partly changed database.
func interruptMigration(t *testing.T, path string) string {
	t.Helper()
	pool, err := sql.Open("sqlite", fileURI(path, nil))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = pool.Close() }()
	staged, err := snapshotBeforeMigration(t.Context(), pool, path, 1, 3)
	if err != nil {
		t.Fatal(err)
	}
	if err := markInstall(path, staged); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.ExecContext(t.Context(), "UPDATE server_meta SET value = 'partial' WHERE key = 'test'"); err != nil {
		t.Fatal(err)
	}
	return staged
}

func assertGone(t *testing.T, paths ...string) {
	t.Helper()
	for _, p := range paths {
		if _, err := os.Stat(p); !errors.Is(err, os.ErrNotExist) {
			t.Errorf("%s still present: %v", filepath.Base(p), err)
		}
	}
}

// The next start, even by the old version, rolls back first.
func TestOpenRollsBackAnInterruptedMigration(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	staged := interruptMigration(t, path)
	checkState(t, openWithMigrations(t, path, old), 1, "before")
	assertGone(t, installMarker(path), staged)
}

// A crash after the swap but before the marker was cleared must not block
// startup: the prepared file is gone because it was installed.
func TestOpenFinishesAnInstallThatAlreadyHappened(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	staged := filepath.Join(filepath.Dir(path), installPrefix(path)+"gone")
	if err := markInstall(path, staged); err != nil {
		t.Fatal(err)
	}
	checkState(t, openWithMigrations(t, path, old), 1, "before")
	assertGone(t, installMarker(path))
}

func TestOpenTreatsAnEmptyMarkerAsCleared(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	if err := os.WriteFile(installMarker(path), nil, 0o600); err != nil {
		t.Fatal(err)
	}
	checkState(t, openWithMigrations(t, path, old), 1, "before")
	assertGone(t, installMarker(path))
}

// Markers belong to one database file, not to its directory.
func TestInterruptedMigrationDoesNotTouchAnotherDatabase(t *testing.T) {
	old, _ := testMigrations(t)
	a := seedVersionOne(t, old)
	staged := interruptMigration(t, a)
	b := filepath.Join(filepath.Dir(a), "other.db")
	openWithMigrations(t, b, old)
	if _, err := os.Stat(installMarker(a)); err != nil {
		t.Fatalf("opening another database consumed this one's marker: %v", err)
	}
	if _, err := os.Stat(staged); err != nil {
		t.Fatalf("opening another database consumed this one's snapshot: %v", err)
	}
}

// An operator's restore after an interrupted migration wins over the
// migration's pending rollback.
func TestRestoreOverridesAnInterruptedMigration(t *testing.T) {
	old, upgraded := testMigrations(t)
	path := seedVersionOne(t, old)
	if err := openWithMigrations(t, path, upgraded).Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, _ := filepath.Glob(filepath.Join(backupDir(path), "*-v1-to-v2.db"))
	if len(snapshots) != 1 {
		t.Fatalf("snapshots = %v", snapshots)
	}
	interruptMigration(t, path) // snapshots version 2, value "after"

	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	checkState(t, openWithMigrations(t, path, old), 1, "before")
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
