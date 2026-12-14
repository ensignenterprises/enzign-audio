package db

import (
	"path/filepath"
	"strings"
	"testing"
)

func TestUpgradeKeepsExistingDevicesApprovedAndRestores(t *testing.T) {
	ctx := t.Context()
	previous := migrationsThrough(t, "00007_regroup_albums.sql")
	path := filepath.Join(t.TempDir(), "test.db")
	old := openWithMigrations(t, path, previous)
	for _, statement := range []struct {
		query string
		args  []any
	}{
		{`INSERT INTO server_meta (key, value) VALUES ('test', 'before')`, nil},
		{`INSERT INTO profiles VALUES ('test-profile', 'Test Owner', 'test owner', 'admin', 1, 1)`, nil},
		{`INSERT INTO devices (id, profile_id, node_key, name, paired_at_ms) VALUES ('remote', 'test-profile', ?, 'Phone', 42)`, []any{testNodeKey}},
		{`INSERT INTO devices (id, profile_id, name, paired_at_ms, lan_digest) VALUES ('home', 'test-profile', 'Tablet', 43, zeroblob(32))`, nil},
	} {
		if _, err := old.ExecContext(ctx, statement.query, statement.args...); err != nil {
			t.Fatal(err)
		}
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00011_device_approval.sql"))
	checkState(t, upgraded, 11, "before")
	rows, err := upgraded.QueryContext(ctx, `SELECT id, approved_at_ms FROM devices ORDER BY id`)
	if err != nil {
		t.Fatal(err)
	}
	approved := map[string]int64{}
	for rows.Next() {
		var id string
		var at int64
		if err := rows.Scan(&id, &at); err != nil {
			t.Fatal(err)
		}
		approved[id] = at
	}
	if err := rows.Close(); err != nil {
		t.Fatal(err)
	}
	if approved["remote"] != 42 || approved["home"] != 43 {
		t.Fatalf("existing devices were not approved at pairing time: %v", approved)
	}
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO devices (id, profile_id, node_key, name, paired_at_ms)
		VALUES ('pending', 'test-profile', ?, 'Friend', 44)`, "nodekey:"+strings.Repeat("1", 64)); err != nil {
		t.Fatal(err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}

	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v7-to-v11.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, previous)
	checkState(t, rolledBack, 7, "before")
	var count int
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM devices`).Scan(&count); err != nil || count != 2 {
		t.Fatalf("restored database has %d devices, error %v", count, err)
	}
}
