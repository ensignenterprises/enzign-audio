package db

import (
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"testing/fstest"
)

// A migration that fails after earlier ones committed is rolled back, so
// repeated failed starts can't leave a half-migrated database or evict the
// snapshot of the last good version.
func TestFailedMigrationRollsBackAcrossRetries(t *testing.T) {
	old, upgraded := testMigrations(t)
	path := seedVersionOne(t, old)
	failing := fstest.MapFS{}
	for name, file := range upgraded.(fstest.MapFS) {
		failing[name] = file
	}
	failing["00003_broken.sql"] = &fstest.MapFile{Data: []byte("-- +goose Up\nSELECT * FROM missing_table;\n")}

	for range keepSnapshots + 1 {
		database, err := open(path, failing)
		if err == nil {
			_ = database.Close()
			t.Fatal("broken migration succeeded")
		}
		if strings.Contains(err.Error(), "roll back failed migration") {
			t.Fatalf("rollback failed: %v", err)
		}
	}
	checkState(t, openWithMigrations(t, path, old), 1, "before")
	left, _ := filepath.Glob(filepath.Join(filepath.Dir(path), "*.before-restore-*"))
	if len(left) != 0 {
		t.Fatalf("rolled-back copies left behind: %v", left)
	}
}

// Restore must work even when the current database can't be opened.
func TestRestoreReplacesADamagedDatabase(t *testing.T) {
	old, upgraded := testMigrations(t)
	path := seedVersionOne(t, old)
	if err := openWithMigrations(t, path, upgraded).Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v1-to-v2.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	f, err := os.OpenFile(path, os.O_WRONLY, 0)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := f.WriteAt([]byte(strings.Repeat("x", 100)), 0); err != nil {
		t.Fatal(err)
	}
	if err := f.Close(); err != nil {
		t.Fatal(err)
	}

	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	checkState(t, openWithMigrations(t, path, old), 1, "before")
	kept, _ := filepath.Glob(path + ".before-restore-*")
	if len(kept) != 1 {
		t.Fatalf("replaced database kept = %v, want one copy", kept)
	}
}

func TestRestoreThroughSymlinkSeesTheServerLock(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("symlinks need extra privileges on Windows")
	}
	dir := t.TempDir()
	live := filepath.Join(dir, "live.db")
	database, err := Open(live)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	alias := filepath.Join(dir, "alias.db")
	if err := os.Symlink(live, alias); err != nil {
		t.Fatal(err)
	}
	if err := Restore(filepath.Join(t.TempDir(), "unused.db"), alias); err == nil || !strings.Contains(err.Error(), "already open") {
		t.Fatalf("restore through a symlink with the server running: %v", err)
	}
}

func TestOpenRestrictsDatabaseInASharedDirectory(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("Unix permissions")
	}
	dir := filepath.Join(t.TempDir(), "shared")
	if err := os.Mkdir(dir, 0o755); err != nil { //nolint:gosec // the test needs a shared directory
		t.Fatal(err)
	}
	path := filepath.Join(dir, "enzign-audio.db")
	database, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	if _, err := database.ExecContext(t.Context(), "INSERT INTO server_meta VALUES ('k', 'v')"); err != nil {
		t.Fatal(err)
	}
	for _, sidecar := range sidecars {
		info, err := os.Stat(path + sidecar)
		if err != nil {
			continue
		}
		if perm := info.Mode().Perm(); perm&0o077 != 0 {
			t.Errorf("%s has mode %v, want no group or other access", filepath.Base(path+sidecar), perm)
		}
	}
}
