package db

import (
	"database/sql"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"testing"
)

func TestOpenCurrentWritableLeavesForeignDatabasesAlone(t *testing.T) {
	// Another program's database, in rollback-journal mode, at the server's path.
	path := filepath.Join(t.TempDir(), "enzign-audio.db")
	other, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	latest, err := latestVersion()
	if err != nil {
		t.Fatal(err)
	}
	// Same migration tool and the server's current version number, other tables.
	if _, err := other.Exec(fmt.Sprintf(`CREATE TABLE goose_db_version (id INTEGER PRIMARY KEY, version_id INTEGER, is_applied INTEGER);
		CREATE TABLE app_user (id TEXT);
		INSERT INTO goose_db_version (version_id, is_applied) VALUES (%d, 1)`, latest)); err != nil {
		t.Fatal(err)
	}
	_ = other.Close()
	if _, err := OpenCurrentWritable(path); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("err = %v, want ErrNotCurrent", err)
	}
	if _, err := os.Stat(path + "-wal"); !errors.Is(err, os.ErrNotExist) {
		t.Error("opening created a write-ahead log")
	}
	check, err := sql.Open("sqlite", fileURI(path, map[string][]string{"mode": {"ro"}}))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = check.Close() }()
	var mode string
	if err := check.QueryRow("PRAGMA journal_mode").Scan(&mode); err != nil || mode != "delete" {
		t.Errorf("journal_mode = %q, %v; want delete, unchanged", mode, err)
	}
}

func TestSnapshotRefusesAnExistingEmptyFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "current.db")
	database, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = database.Close() }()
	dest := filepath.Join(t.TempDir(), "snap.db")
	if err := os.WriteFile(dest, nil, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := database.Snapshot(t.Context(), dest); err == nil {
		t.Error("Snapshot wrote into an existing file")
	}
	if info, err := os.Stat(dest); err != nil || info.Size() != 0 || runtime.GOOS != "windows" && info.Mode().Perm() != 0o644 {
		t.Errorf("the existing file changed: %v, %v", info, err)
	}
}
