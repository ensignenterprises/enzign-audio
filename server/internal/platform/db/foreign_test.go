package db

import (
	"context"
	"os"
	"path/filepath"
	"testing"
)

func copyTo(t *testing.T, src, dst string) {
	t.Helper()
	data, err := os.ReadFile(src)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dst, data, 0o600); err != nil {
		t.Fatal(err)
	}
}

func TestOpenForeignReadsACopyWithItsLog(t *testing.T) {
	dir := t.TempDir()
	live := filepath.Join(dir, "live.db")
	database, err := Open(live)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = database.Close() }()
	if _, err := database.Exec("CREATE TABLE x (v INTEGER); INSERT INTO x VALUES (7)"); err != nil {
		t.Fatal(err)
	}
	// Copy while open, so the row may still be only in the write-ahead log.
	copyDir := filepath.Join(dir, "copy")
	if err := os.Mkdir(copyDir, 0o700); err != nil {
		t.Fatal(err)
	}
	copied := filepath.Join(copyDir, "other.db")
	copyTo(t, live, copied)
	copyTo(t, live+"-wal", copied+"-wal")
	before, _ := os.ReadFile(copied)

	// A relative path is resolved against the working directory.
	t.Chdir(copyDir)
	foreign, err := OpenForeign(context.Background(), "other.db")
	if err != nil {
		t.Fatal(err)
	}
	var v int
	if err := foreign.QueryRow("SELECT v FROM x").Scan(&v); err != nil || v != 7 {
		t.Fatalf("read %d, %v; want 7 from the copied log", v, err)
	}
	if _, err := foreign.Exec("INSERT INTO x VALUES (8)"); err == nil {
		t.Error("a foreign database accepted a write")
	}
	_ = foreign.Close()
	if after, _ := os.ReadFile(copied); string(before) != string(after) {
		t.Error("OpenForeign changed the database file")
	}

	bogus := filepath.Join(copyDir, "bogus.db")
	if err := os.WriteFile(bogus, []byte("not a database, just text padded out to look like a page"), 0o600); err != nil {
		t.Fatal(err)
	}
	if bad, err := OpenForeign(context.Background(), bogus); err == nil {
		_ = bad.Close()
		t.Fatal("opened a file that is not a database")
	}
	if bad, err := OpenForeign(context.Background(), filepath.Join(dir, "missing.db")); err == nil {
		_ = bad.Close()
		t.Fatal("opened a missing database")
	}
}
