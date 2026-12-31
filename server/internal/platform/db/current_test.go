package db

import (
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"testing"
)

func TestOpenCurrentNeverChangesTheDatabase(t *testing.T) {
	dir := t.TempDir()
	missing := filepath.Join(dir, "missing.db")
	if _, err := OpenCurrent(missing); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("missing database: err = %v, want ErrNotCurrent", err)
	}
	if _, err := os.Stat(missing); !errors.Is(err, os.ErrNotExist) {
		t.Fatal("OpenCurrent created a database")
	}

	old := filepath.Join(dir, "old.db")
	database, err := open(old, migrationsThrough(t, "00002_library.sql"))
	if err != nil {
		t.Fatal(err)
	}
	_ = database.Close()
	if err := os.Chmod(old, 0o640); err != nil {
		t.Fatal(err)
	}
	before, _ := os.ReadFile(old)
	if _, err := OpenCurrent(old); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("old schema: err = %v, want ErrNotCurrent", err)
	}
	if after, _ := os.ReadFile(old); string(before) != string(after) {
		t.Error("OpenCurrent changed an old database")
	}
	if info, _ := os.Stat(old); runtime.GOOS != "windows" && info.Mode().Perm() != 0o640 {
		t.Errorf("OpenCurrent changed permissions to %v", info.Mode().Perm())
	}

	current := filepath.Join(dir, "current.db")
	database, err = Open(current)
	if err != nil {
		t.Fatal(err)
	}
	_ = database.Close()
	database, err = OpenCurrent(current)
	if err != nil {
		t.Fatalf("current database: %v", err)
	}
	if _, err := Open(current); err == nil {
		t.Error("the server could open the database during a dry run")
	}
	if _, err := database.Exec("CREATE TABLE y (v INTEGER)"); err == nil {
		t.Error("OpenCurrent accepted a write")
	}
	_ = database.Close()

	// A pending replacement is found through a symlink, and left alone.
	link := filepath.Join(dir, "link.db")
	if err := os.Symlink(current, link); err != nil {
		t.Skip("symlinks unavailable:", err)
	}
	if err := os.WriteFile(installMarker(current), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := OpenCurrent(link); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("pending install via symlink: err = %v, want ErrNotCurrent", err)
	}
	if _, err := os.Stat(installMarker(current)); err != nil {
		t.Errorf("OpenCurrent touched the pending install: %v", err)
	}
}

func TestOpenCurrentWritableWritesOnlyCurrentDatabases(t *testing.T) {
	dir := t.TempDir()
	missing := filepath.Join(dir, "missing.db")
	if _, err := OpenCurrentWritable(missing); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("missing database: err = %v, want ErrNotCurrent", err)
	}
	if _, err := os.Stat(missing); !errors.Is(err, os.ErrNotExist) {
		t.Fatal("OpenCurrentWritable created a database")
	}
	old := filepath.Join(dir, "old.db")
	database, err := open(old, migrationsThrough(t, "00002_library.sql"))
	if err != nil {
		t.Fatal(err)
	}
	_ = database.Close()
	if _, err := OpenCurrentWritable(old); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("old schema: err = %v, want ErrNotCurrent", err)
	}

	current := filepath.Join(dir, "current.db")
	database, err = Open(current)
	if err != nil {
		t.Fatal(err)
	}
	_ = database.Close()
	database, err = OpenCurrentWritable(current)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = database.Close() }()
	if _, err := Open(current); err == nil {
		t.Error("the server could open the database during an import")
	}
	if _, err := database.Exec("INSERT INTO server_meta (key, value) VALUES ('k', 'v')"); err != nil {
		t.Fatalf("write: %v", err)
	}
	var fk int
	if err := database.QueryRow("PRAGMA foreign_keys").Scan(&fk); err != nil || fk != 1 {
		t.Errorf("foreign_keys = %d, %v; want on", fk, err)
	}

	snap := filepath.Join(dir, "snap.db")
	if err := database.Snapshot(t.Context(), snap); err != nil {
		t.Fatal(err)
	}
	if info, err := os.Stat(snap); err != nil || runtime.GOOS != "windows" && info.Mode().Perm() != 0o600 {
		t.Fatalf("snapshot: %v, %v; want mode 0600", info, err)
	}
	if err := database.Snapshot(t.Context(), snap); err == nil {
		t.Error("Snapshot overwrote an existing file")
	}
	copyDB, err := OpenForeign(t.Context(), snap)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = copyDB.Close() }()
	var v string
	if err := copyDB.QueryRow("SELECT value FROM server_meta WHERE key = 'k'").Scan(&v); err != nil || v != "v" {
		t.Errorf("snapshot value = %q, %v", v, err)
	}
}
