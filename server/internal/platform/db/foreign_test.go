package db

import (
	"context"
	"os"
	"path/filepath"
	"testing"
)

func TestOpenForeignReadsWithoutWriting(t *testing.T) {
	path := filepath.Join(t.TempDir(), "other.db")
	setup, err := OpenForeign(context.Background(), path)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := setup.Exec("CREATE TABLE x (v INTEGER)"); err == nil {
		t.Fatal("a foreign database accepted a write")
	}
	_ = setup.Close()

	// A relative path is resolved against the working directory.
	t.Chdir(filepath.Dir(path))
	rel, err := OpenForeign(context.Background(), filepath.Base(path))
	if err != nil {
		t.Fatalf("relative path: %v", err)
	}
	if err := rel.Ping(); err != nil {
		t.Fatal(err)
	}
	_ = rel.Close()

	if err := os.WriteFile(path, []byte("not a database, just text padded out to look like a page"), 0o600); err != nil {
		t.Fatal(err)
	}
	if db, err := OpenForeign(context.Background(), path); err == nil {
		_ = db.Close()
		t.Fatal("opened a file that is not a database")
	}
}
