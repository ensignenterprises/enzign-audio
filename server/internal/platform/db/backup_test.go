package db

import (
	"context"
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"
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

// A server that was killed leaves its last changes in the write-ahead log, and
// a restore keeps both files. Restoring the kept database must bring them back.
func TestUndoingARestoreKeepsChangesFromTheLog(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "enzign-audio.db")
	live, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	backup := filepath.Join(dir, "copy.db")
	if err := Backup(t.Context(), path, backup); err != nil {
		t.Fatal(err)
	}
	addProfile(t, live, "only-in-the-log")
	killed := filepath.Join(t.TempDir(), "enzign-audio.db")
	for _, suffix := range []string{"", "-wal"} {
		if err := copyFile(path+suffix, killed+suffix); err != nil {
			t.Fatal(err)
		}
	}
	if err := live.Close(); err != nil {
		t.Fatal(err)
	}

	if err := RestoreBackup(backup, killed); err != nil {
		t.Fatal(err)
	}
	kept, err := filepath.Glob(killed + ".before-restore-*")
	if err != nil || len(kept) != 1 {
		t.Fatalf("kept databases = %v, %v", kept, err)
	}
	if err := RestoreBackup(kept[0], killed); err != nil {
		t.Fatal(err)
	}
	restored, err := Open(killed)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = restored.Close() }()
	if n := profileCount(t, restored); n != 1 {
		t.Fatalf("restored database has %d profiles, want the 1 from the log", n)
	}
	if left, _ := filepath.Glob(filepath.Join(filepath.Dir(killed), ".restore-*")); len(left) != 0 {
		t.Fatalf("left behind: %v", left)
	}
}

func TestAnInterruptedBackupLeavesNoFile(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "enzign-audio.db")
	database, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = database.Close() }()
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	out := filepath.Join(dir, "out")
	if err := os.Mkdir(out, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := Backup(ctx, path, filepath.Join(out, "copy.db")); err == nil {
		t.Fatal("a cancelled backup succeeded")
	}
	if left, err := os.ReadDir(out); err != nil || len(left) != 0 {
		t.Fatalf("left behind: %v, %v", left, err)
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
	// Another program that numbers its tables' versions the same way.
	lookalike := filepath.Join(dir, "lookalike.db")
	if pool, err = sql.Open("sqlite", fileURI(lookalike, nil)); err != nil {
		t.Fatal(err)
	}
	for _, statement := range []string{
		"CREATE TABLE notes (id)",
		"CREATE TABLE " + versionTable + " (id INTEGER PRIMARY KEY AUTOINCREMENT, version_id INTEGER NOT NULL, is_applied INTEGER NOT NULL, tstamp TIMESTAMP)",
		"INSERT INTO " + versionTable + " (version_id, is_applied) VALUES (0, 1), (3, 1)",
	} {
		if _, err := pool.ExecContext(t.Context(), statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := pool.Close(); err != nil {
		t.Fatal(err)
	}
	text := filepath.Join(dir, "notes.txt")
	if err := os.WriteFile(text, []byte("not a database"), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, file := range []string{newer, other, lookalike, text, dir} {
		if err := RestoreBackup(file, path); !errors.Is(err, ErrNotBackup) {
			t.Errorf("%s: err = %v, want ErrNotBackup", filepath.Base(file), err)
		}
	}
	if kept, _ := filepath.Glob(path + ".before-restore-*"); len(kept) != 0 {
		t.Fatalf("a refused restore touched the database: %v", kept)
	}
}

func TestLatestBackup(t *testing.T) {
	dataDir := filepath.Join(t.TempDir(), "Archive [old")
	if path, _, err := LatestBackup(dataDir); err != nil || path != "" {
		t.Fatalf("without backups: %q, %v", path, err)
	}
	newest := time.Date(2026, 12, 30, 1, 2, 3, 0, time.UTC)
	for _, at := range []time.Time{newest.Add(-time.Hour), newest, newest.Add(-48 * time.Hour)} {
		file, err := BackupFile(dataDir, at)
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(file, nil, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	// Snapshots from before an upgrade are in the same folder.
	if err := os.WriteFile(filepath.Join(dataDir, "backups", "20270101-000000-v1-to-v2.db"), nil, 0o600); err != nil {
		t.Fatal(err)
	}
	path, made, err := LatestBackup(dataDir)
	if err != nil || !made.Equal(newest) || filepath.Base(path) != "enzign-audio-backup-20261230-010203.db" {
		t.Fatalf("latest = %q at %v, %v", path, made, err)
	}
}
