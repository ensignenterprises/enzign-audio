package db

import (
	"path/filepath"
	"testing"
)

func TestHomeAddressKeepsDevicesAndRestores(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	previous := migrationsThrough(t, "00018_server_settings.sql")
	old := openWithMigrations(t, path, previous)
	for _, statement := range []string{
		`INSERT INTO server_meta (key, value) VALUES ('test', 'before')`,
		`INSERT INTO profiles VALUES ('test-profile', 'Test Owner', 'test owner', 'admin', 1, 1)`,
		`INSERT INTO devices (id, profile_id, name, paired_at_ms, lan_digest, approved_at_ms) VALUES ('home', 'test-profile', 'Tablet', 43, zeroblob(32), 43)`,
	} {
		if _, err := old.ExecContext(ctx, statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}
	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00019_device_home_address.sql"))
	checkState(t, upgraded, 19, "before")
	var unknown bool
	if err := upgraded.QueryRowContext(ctx, `SELECT home_address IS NULL FROM devices WHERE id = 'home'`).Scan(&unknown); err != nil || !unknown {
		t.Fatalf("existing device: unknown address %v, %v", unknown, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v18-to-v19.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	checkState(t, openWithMigrations(t, path, previous), 18, "before")
}
