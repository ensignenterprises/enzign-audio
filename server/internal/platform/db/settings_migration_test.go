package db

import (
	"path/filepath"
	"strings"
	"testing"
)

// An older server must stop at a database with settings: it would ignore
// them, and could let devices in that the owner had locked out.
func TestSettingsStopAnOlderServer(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	old := migrationsThrough(t, "00017_ebook_file_names.sql")
	database := openWithMigrations(t, path, old)
	if _, err := database.ExecContext(ctx, `INSERT INTO server_meta (key, value) VALUES ('test', 'before')`); err != nil {
		t.Fatal(err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00018_server_settings.sql"))
	checkState(t, upgraded, 18, "before")
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO server_settings VALUES (1, '{"awayFromHome":false}')`); err != nil {
		t.Fatal(err)
	}
	for _, bad := range []string{`INSERT INTO server_settings VALUES (2, '{}')`, `UPDATE server_settings SET settings = 'x'`} {
		if _, err := upgraded.ExecContext(ctx, bad); err == nil {
			t.Errorf("accepted %s", bad)
		}
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	if opened, err := open(path, old); err == nil || !strings.Contains(err.Error(), "newer than supported") {
		if err == nil {
			_ = opened.Close()
		}
		t.Fatalf("older server: %v", err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v17-to-v18.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	checkState(t, openWithMigrations(t, path, old), 17, "before")
}
