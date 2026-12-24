package db

import (
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"testing"
)

func profileCount(t *testing.T, database *DB) int {
	t.Helper()
	var n int
	if err := database.QueryRowContext(t.Context(), "SELECT count(*) FROM profiles").Scan(&n); err != nil {
		t.Fatal(err)
	}
	return n
}

func addProfile(t *testing.T, database *DB, id string) {
	t.Helper()
	const insert = `INSERT INTO profiles (id, display_name, name_key, role, created_at_ms, updated_at_ms) VALUES (?, ?, ?, 'admin', 0, 0)`
	if _, err := database.ExecContext(t.Context(), insert, id, id, id); err != nil {
		t.Fatal(err)
	}
}

func TestBackupOfARunningServerRestoresIt(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "enzign-audio.db")
	running, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	addProfile(t, running, "before")
	backup := filepath.Join(dir, "copy.db")
	if err := Backup(t.Context(), path, backup); err != nil {
		t.Fatalf("back up while the server holds the database: %v", err)
	}
	if info, err := os.Stat(backup); err != nil || (runtime.GOOS != "windows" && info.Mode().Perm() != 0o600) {
		t.Fatalf("backup file: %v, %v", info, err)
	}
	if err := Backup(t.Context(), path, backup); err == nil {
		t.Fatal("a second backup replaced the first")
	}
	addProfile(t, running, "after")
	if err := RestoreBackup(backup, path); err == nil {
		t.Fatal("restored under a running server")
	}
	if err := running.Close(); err != nil {
		t.Fatal(err)
	}

	if err := RestoreBackup(backup, path); err != nil {
		t.Fatal(err)
	}
	restored, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = restored.Close() }()
	if n := profileCount(t, restored); n != 1 {
		t.Fatalf("restored database has %d profiles, want the 1 from the backup", n)
	}
	if kept, _ := filepath.Glob(path + ".before-restore-*"); len(kept) == 0 {
		t.Fatal("the replaced database was not kept")
	}
}

func TestBackupNeedsADatabase(t *testing.T) {
	dir := t.TempDir()
	dest := filepath.Join(dir, "copy.db")
	if err := Backup(t.Context(), filepath.Join(dir, "missing.db"), dest); !errors.Is(err, ErrNotCurrent) {
		t.Fatalf("err = %v, want ErrNotCurrent", err)
	}
	if _, err := os.Stat(dest); !errors.Is(err, os.ErrNotExist) {
		t.Fatal("a failed backup left a file")
	}
}

func TestRestoreBackupRefusesOtherFiles(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "enzign-audio.db")
	database, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	newer := filepath.Join(dir, "newer.db")
	if err := Backup(t.Context(), path, newer); err != nil {
		t.Fatal(err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	pool, err := sql.Open("sqlite", fileURI(newer, nil))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.ExecContext(t.Context(), `INSERT INTO `+versionTable+` (version_id, is_applied) VALUES (99999, 1)`); err != nil {
		t.Fatal(err)
	}
	if err := pool.Close(); err != nil {
		t.Fatal(err)
	}
	other := filepath.Join(dir, "other.db")
	if pool, err = sql.Open("sqlite", fileURI(other, nil)); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.ExecContext(t.Context(), "CREATE TABLE notes (id)"); err != nil {
		t.Fatal(err)
	}
	if err := pool.Close(); err != nil {
		t.Fatal(err)
	}
	text := filepath.Join(dir, "notes.txt")
	if err := os.WriteFile(text, []byte("not a database"), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, file := range []string{newer, other, text, dir} {
		if err := RestoreBackup(file, path); !errors.Is(err, ErrNotBackup) {
			t.Errorf("%s: err = %v, want ErrNotBackup", filepath.Base(file), err)
		}
	}
	if kept, _ := filepath.Glob(path + ".before-restore-*"); len(kept) != 0 {
		t.Fatalf("a refused restore touched the database: %v", kept)
	}
}
