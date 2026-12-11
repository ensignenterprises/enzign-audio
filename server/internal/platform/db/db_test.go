package db

import (
	"context"
	"database/sql"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"testing/fstest"

	"modernc.org/sqlite"
)

type schemaReader interface {
	QueryRowContext(context.Context, string, ...any) *sql.Row
}

func TestOpenAppliesPragmasOnEveryConnection(t *testing.T) {
	path := filepath.Join(t.TempDir(), "data", "database # %.db")
	database, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	if _, err := os.Stat(path); err != nil {
		t.Fatal(err)
	}

	ctx := t.Context()
	first, err := database.Conn(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = first.Close() }()
	second, err := database.Conn(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = second.Close() }()
	for pragma, want := range map[string]string{
		"journal_mode": "wal", "foreign_keys": "1", "synchronous": "2", "busy_timeout": "10000",
	} {
		for i, conn := range []schemaReader{first, second} {
			var got string
			if err := conn.QueryRowContext(ctx, "PRAGMA "+pragma).Scan(&got); err != nil || got != want {
				t.Fatalf("connection %d PRAGMA %s = %q, %v, want %q", i+1, pragma, got, err, want)
			}
		}
	}

	if _, err := second.ExecContext(ctx, "PRAGMA busy_timeout(0)"); err != nil {
		t.Fatal(err)
	}
	tx, err := first.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = tx.Rollback() }()
	_, err = second.ExecContext(ctx, "BEGIN IMMEDIATE")
	var sqliteErr *sqlite.Error
	const sqliteBusy = 5
	if !errors.As(err, &sqliteErr) || sqliteErr.Code() != sqliteBusy {
		if err == nil {
			_, _ = second.ExecContext(ctx, "ROLLBACK")
		}
		t.Fatalf("second writer got %v, want SQLITE_BUSY from an immediate transaction", err)
	}
}

func TestOpenCreatesInitialSchemaWithoutSnapshot(t *testing.T) {
	path := filepath.Join(t.TempDir(), "test.db")
	for i := 0; i < 2; i++ {
		database, err := Open(path)
		if err != nil {
			t.Fatal(err)
		}
		if err := database.Check(t.Context()); err != nil {
			t.Errorf("metadata table unreachable: %v", err)
		}
		if err := database.Close(); err != nil {
			t.Fatal(err)
		}
		if _, err := os.Stat(filepath.Join(filepath.Dir(path), "backups")); !errors.Is(err, os.ErrNotExist) {
			t.Fatalf("startup %d created a backup directory: %v", i+1, err)
		}
	}
}

func TestOpenAndRestoreRequireExclusiveOwnership(t *testing.T) {
	path := filepath.Join(t.TempDir(), "test.db")
	database, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	second, err := Open(path)
	if err == nil {
		_ = second.Close()
		t.Fatal("opened a database already owned by the server")
	}
	if err := Restore(filepath.Join(t.TempDir(), "unused.db"), path); err == nil || !strings.Contains(err.Error(), "already open") {
		t.Fatalf("restore with server running: %v", err)
	}
}

func migrationsThrough(t *testing.T, last string) fs.FS {
	t.Helper()
	source := fstest.MapFS{}
	entries, err := migrations.ReadDir("migrations")
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		data, err := migrations.ReadFile("migrations/" + entry.Name())
		if err != nil {
			t.Fatal(err)
		}
		source[entry.Name()] = &fstest.MapFile{Data: data}
		if entry.Name() == last {
			return source
		}
	}
	t.Fatalf("migration %q not found", last)
	return nil
}

func testMigrations(t *testing.T) (fs.FS, fs.FS) {
	t.Helper()
	const initial = "00001_server_meta.sql"
	contents, err := migrations.ReadFile("migrations/" + initial)
	if err != nil {
		t.Fatal(err)
	}
	old := fstest.MapFS{initial: {Data: contents}}
	upgraded := fstest.MapFS{
		initial: old[initial],
		"00002_update_metadata.sql": {Data: []byte(`-- +goose Up
UPDATE server_meta SET value = 'after' WHERE key = 'test';
-- +goose Down
UPDATE server_meta SET value = 'before' WHERE key = 'test';
`)},
	}
	return old, upgraded
}
