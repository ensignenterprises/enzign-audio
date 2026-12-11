package db

import (
	"path/filepath"
	"testing"
)

func TestUpgradeHomeNetworkAndRestoreDevicesSchema(t *testing.T) {
	ctx := t.Context()
	v5 := migrationsThrough(t, "00005_devices.sql")
	path := filepath.Join(t.TempDir(), "test.db")
	old := openWithMigrations(t, path, v5)
	for _, statement := range []struct {
		query string
		args  []any
	}{
		{`INSERT INTO server_meta (key, value) VALUES ('test', 'before')`, nil},
		{`INSERT INTO profiles VALUES ('test-profile', 'Test Owner', 'test owner', 'admin', 1, 1)`, nil},
		{`INSERT INTO devices VALUES ('test-device', 'test-profile', ?, 'Test Phone', 1)`, []any{testNodeKey}},
		{`INSERT INTO remote_identity VALUES (1, ?, zeroblob(32), '{}', 1)`, []any{testNodePrivate}},
	} {
		if _, err := old.ExecContext(ctx, statement.query, statement.args...); err != nil {
			t.Fatal(err)
		}
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}

	checkRemoteRows := func(database *DB) {
		t.Helper()
		var id, name, nodeKey, privateKey, region string
		err := database.QueryRowContext(ctx, `SELECT devices.id, devices.name, devices.node_key,
			remote_identity.node_private, remote_identity.derp_region FROM devices, remote_identity WHERE devices.id = 'test-device'`).
			Scan(&id, &name, &nodeKey, &privateKey, &region)
		if err != nil || id != "test-device" || name != "Test Phone" || nodeKey != testNodeKey ||
			privateKey != testNodePrivate || region != "{}" {
			t.Fatalf("migration failed to preserve tailcat pairing and identity: %v", err)
		}
	}
	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00006_home_network.sql"))
	checkState(t, upgraded, 6, "before")
	checkRemoteRows(upgraded)
	const insert = `INSERT INTO devices (id, profile_id, name, paired_at_ms, lan_digest)
		VALUES ('lan-only', 'test-profile', 'New Phone', 1, ?)`
	for _, digest := range [][]byte{nil, make([]byte, 31)} {
		if _, err := upgraded.ExecContext(ctx, insert, digest); err == nil {
			t.Fatal("accepted a LAN-only device without a valid digest")
		}
	}
	if _, err := upgraded.ExecContext(ctx, insert, make([]byte, 32)); err != nil {
		t.Fatal(err)
	}
	if _, err := upgraded.ExecContext(ctx, `UPDATE devices SET lan_digest = zeroblob(32) WHERE id = 'test-device'`); err == nil {
		t.Fatal("accepted a duplicate LAN credential digest")
	}
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO lan_identity VALUES (1, X'01')`); err != nil {
		t.Fatal(err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}

	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v5-to-v6.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, v5)
	checkState(t, rolledBack, 5, "before")
	checkRemoteRows(rolledBack)
	var count int
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM devices`).Scan(&count); err != nil || count != 1 {
		t.Fatalf("restored database has %d devices, error %v", count, err)
	}
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name = 'lan_identity'`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d LAN identity tables, error %v", count, err)
	}
}
