package db

import (
	"errors"
	"os"
	"path/filepath"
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
	if info, _ := os.Stat(old); info.Mode().Perm() != 0o640 {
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
