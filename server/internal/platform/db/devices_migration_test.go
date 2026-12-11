package db

import (
	"path/filepath"
	"strings"
	"testing"
)

const (
	testNodeKey     = "nodekey:0000000000000000000000000000000000000000000000000000000000000001"
	testNodePrivate = "privkey:0000000000000000000000000000000000000000000000000000000000000002"
)

func TestUpgradeToDevicesAndRestoreProfilesSchema(t *testing.T) {
	ctx := t.Context()
	previous := migrationsThrough(t, "00004_profiles.sql")
	path := filepath.Join(t.TempDir(), "test.db")
	database := openWithMigrations(t, path, previous)
	for _, statement := range []string{
		`INSERT INTO server_meta (key, value) VALUES ('test', 'before')`,
		`INSERT INTO profiles VALUES ('test-profile', 'Test Owner', 'test owner', 'admin', 1, 1)`,
	} {
		if _, err := database.ExecContext(ctx, statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00005_devices.sql"))
	checkState(t, upgraded, 5, "before")
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO devices VALUES ('test-device', 'test-profile', ?, 'Test Phone', 1)`, testNodeKey); err != nil {
		t.Fatal(err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}

	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v4-to-v5.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, previous)
	checkState(t, rolledBack, 4, "before")
	var count int
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name IN ('devices', 'remote_identity')`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d device tables, error %v", count, err)
	}
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM profiles`).Scan(&count); err != nil || count != 1 {
		t.Fatalf("restored database has %d profiles, error %v", count, err)
	}
}

func TestDevicesSchemaConstraints(t *testing.T) {
	database := openWithMigrations(t, filepath.Join(t.TempDir(), "test.db"), migrationsThrough(t, "00005_devices.sql"))
	ctx := t.Context()
	if _, err := database.ExecContext(ctx, `INSERT INTO profiles VALUES ('test-profile', 'Test Owner', 'test owner', 'admin', 1, 1)`); err != nil {
		t.Fatal(err)
	}
	const insert = `INSERT INTO devices (id, profile_id, node_key, name, paired_at_ms) VALUES (?, ?, ?, ?, 1)`
	if _, err := database.ExecContext(ctx, insert, "test-device", "test-profile", testNodeKey, "Test Phone"); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		label, profile, key string
		name                any
	}{
		{"missing profile", "nobody", strings.Replace(testNodeKey, "1", "3", 1), "Phone"},
		{"duplicate key", "test-profile", testNodeKey, "Phone"},
		{"raw key", "test-profile", strings.Repeat("0", 72), "Phone"},
		{"short key", "test-profile", "nodekey:00", "Phone"},
		{"empty name", "test-profile", strings.Replace(testNodeKey, "1", "4", 1), ""},
		{"overlong name", "test-profile", strings.Replace(testNodeKey, "1", "5", 1), strings.Repeat("猫", 65)},
		{"null name", "test-profile", strings.Replace(testNodeKey, "1", "6", 1), nil},
	} {
		if _, err := database.ExecContext(ctx, insert, "other-device", tc.profile, tc.key, tc.name); err == nil {
			t.Fatalf("accepted %s", tc.label)
		}
	}

	const identity = `INSERT INTO remote_identity (id, node_private, preshared_key, derp_region, created_at_ms) VALUES (?, ?, ?, ?, 1)`
	psk := make([]byte, 32)
	for _, tc := range []struct {
		label  string
		id     int
		key    string
		psk    []byte
		region any
	}{
		{"second row", 2, testNodePrivate, psk, nil},
		{"public key as private", 1, testNodeKey, psk, nil},
		{"short pre-shared key", 1, testNodePrivate, psk[:16], nil},
		{"region that is not JSON", 1, testNodePrivate, psk, "{"},
	} {
		if _, err := database.ExecContext(ctx, identity, tc.id, tc.key, tc.psk, tc.region); err == nil {
			t.Fatalf("accepted %s", tc.label)
		}
	}
	if _, err := database.ExecContext(ctx, identity, 1, testNodePrivate, psk, nil); err != nil {
		t.Fatal(err)
	}

	if _, err := database.ExecContext(ctx, `DELETE FROM profiles`); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := database.QueryRowContext(ctx, `SELECT count(*) FROM devices`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("%d devices outlived their profile, error %v", count, err)
	}
}
