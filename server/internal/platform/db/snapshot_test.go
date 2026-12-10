package db

import (
	"database/sql"
	"errors"
	"io/fs"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestOpenSnapshotsOldRowsAndVersionBeforeUpgrade(t *testing.T) {
	old, upgraded := testMigrations(t)
	path := seedVersionOne(t, old)
	dir := filepath.Join(filepath.Dir(path), "backups")
	if _, err := os.Stat(dir); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("fresh database made a backup directory: %v", err)
	}

	for i := 0; i < 2; i++ {
		database := openWithMigrations(t, path, upgraded)
		checkState(t, database, 2, "after")
		if err := database.Close(); err != nil {
			t.Fatal(err)
		}
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 1 || !strings.HasSuffix(entries[0].Name(), "-v1-to-v2.db") {
		t.Fatalf("expected one snapshot from version 1 to version 2, got %v", entries)
	}
	snapshot := filepath.Join(dir, entries[0].Name())
	copyDB, err := sql.Open("sqlite", fileURI(snapshot, url.Values{"mode": {"ro"}, "immutable": {"1"}}))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = copyDB.Close() }()
	checkState(t, copyDB, 1, "before")

	if err := Restore(snapshot, path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, old)
	checkState(t, rolledBack, 1, "before")
	checkState(t, copyDB, 1, "before")
}

func TestFailedSnapshotBlocksMigration(t *testing.T) {
	old, upgraded := testMigrations(t)
	path := seedVersionOne(t, old)
	dir := filepath.Join(filepath.Dir(path), "backups")
	if err := os.WriteFile(dir, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	database, err := open(path, upgraded)
	if err == nil {
		_ = database.Close()
		t.Fatal("migration ran without a snapshot")
	}
	if !strings.Contains(err.Error(), "snapshot SQLite database before migrating from version 1 to 2") {
		t.Fatalf("unexpected error: %v", err)
	}
	checkState(t, openWithMigrations(t, path, old), 1, "before")
}

func TestOpenSnapshotsAnUnversionedSchema(t *testing.T) {
	path := filepath.Join(t.TempDir(), "existing.db")
	pool, err := sql.Open("sqlite", fileURI(path, nil))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = pool.Close() }()
	if _, err := pool.ExecContext(t.Context(), "CREATE TABLE existing (value TEXT)"); err != nil {
		t.Fatal(err)
	}
	if err := pool.Close(); err != nil {
		t.Fatal(err)
	}
	old, _ := testMigrations(t)
	openWithMigrations(t, path, old)
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v0-to-v1.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v, want one snapshot from version 0 to version 1", snapshots, err)
	}
	before, err := sql.Open("sqlite", fileURI(snapshots[0], url.Values{"mode": {"ro"}}))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = before.Close() }()
	var tables string
	if err := before.QueryRowContext(t.Context(), "SELECT group_concat(name) FROM sqlite_schema WHERE type = 'table'").Scan(&tables); err != nil || tables != "existing" {
		t.Fatalf("snapshot tables = %q, %v, want only the original table", tables, err)
	}
}

func TestRestoreRejectsAnEmptySnapshot(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	snapshot := filepath.Join(t.TempDir(), "empty.db")
	if err := os.WriteFile(snapshot, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := Restore(snapshot, path); err == nil {
		t.Fatal("restore accepted an empty snapshot")
	}
	checkState(t, openWithMigrations(t, path, old), 1, "before")
}

func TestPruneSnapshotsKeepsNewestThree(t *testing.T) {
	dir := t.TempDir()
	const newest = "enzign-audio-pre-20261210T150102.123456789Z-v99-to-v100.db"
	expected := map[string]bool{
		"enzign-audio-pre-20261210T150102.123456785Z-v8-to-v9.db":   false,
		"enzign-audio-pre-20261210T150102.123456786Z-v9-to-v10.db":  false,
		"enzign-audio-pre-20261210T150102.123456787Z-v10-to-v11.db": true,
		"enzign-audio-pre-20261210T150102.123456788Z-v11-to-v99.db": true,
		newest:                       true,
		"enzign-audio-pre-manual.db": true,
		".snapshot-in-progress":      true,
		"unrelated.db":               true,
	}
	for name := range expected {
		if err := os.WriteFile(filepath.Join(dir, name), nil, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if err := pruneSnapshots(dir, newest); err != nil {
		t.Fatal(err)
	}
	for name, want := range expected {
		_, err := os.Stat(filepath.Join(dir, name))
		if (want && err != nil) || (!want && !errors.Is(err, os.ErrNotExist)) {
			t.Errorf("%s present = %v, want %v, stat error: %v", name, err == nil, want, err)
		}
	}
}

func openWithMigrations(t *testing.T, path string, source fs.FS) *DB {
	t.Helper()
	database, err := open(path, source)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	return database
}

func seedVersionOne(t *testing.T, source fs.FS) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "database # %.db")
	database := openWithMigrations(t, path, source)
	if _, err := database.ExecContext(t.Context(), "INSERT INTO server_meta VALUES ('test', 'before')"); err != nil {
		t.Fatal(err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	return path
}

func checkState(t *testing.T, database schemaReader, wantVersion int64, wantValue string) {
	t.Helper()
	var version int64
	if err := database.QueryRowContext(t.Context(), "SELECT MAX(version_id) FROM goose_db_version").Scan(&version); err != nil || version != wantVersion {
		t.Fatalf("migration version = %d, %v, want %d", version, err, wantVersion)
	}
	var value string
	if err := database.QueryRowContext(t.Context(), "SELECT value FROM server_meta WHERE key = 'test'").Scan(&value); err != nil || value != wantValue {
		t.Fatalf("metadata = %q, %v, want %q", value, err, wantValue)
	}
}
