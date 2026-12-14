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
	before, _ := os.ReadFile(old)
	if _, err := OpenCurrent(old); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("old schema: err = %v, want ErrNotCurrent", err)
	}
	if after, _ := os.ReadFile(old); string(before) != string(after) {
		t.Error("OpenCurrent changed an old database")
	}
	if entries, _ := os.ReadDir(dir); len(entries) > 2 {
		for _, e := range entries {
			if e.Name() != "old.db" && filepath.Ext(e.Name()) != ".db-wal" && filepath.Ext(e.Name()) != ".db-shm" {
				t.Errorf("OpenCurrent left %s behind", e.Name())
			}
		}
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
	_ = database.Close()

	if err := os.WriteFile(installMarker(current), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := OpenCurrent(current); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("pending install: err = %v, want ErrNotCurrent", err)
	}
}
