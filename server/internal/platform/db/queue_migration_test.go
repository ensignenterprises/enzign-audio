package db

import (
	"path/filepath"
	"testing"
)

func TestQueueFollowsItsProfile(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	database := openWithMigrations(t, path, migrationsThrough(t, "00012_device_approval.sql"))
	for _, statement := range []string{
		`INSERT INTO server_meta (key, value) VALUES ('test', 'before')`,
		`INSERT INTO profiles VALUES ('test-profile', 'Test Member', 'test member', 'member', 1, 1)`,
	} {
		if _, err := database.ExecContext(ctx, statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00013_playback_queue.sql"))
	checkState(t, upgraded, 13, "before")
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO playback_queue VALUES ('test-profile', '{}')`); err != nil {
		t.Fatal(err)
	}
	if _, err := upgraded.ExecContext(ctx, `DELETE FROM profiles WHERE id = 'test-profile'`); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := upgraded.QueryRowContext(ctx, `SELECT count(*) FROM playback_queue`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("rows after deleting the profile = %d, %v", count, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v12-to-v13.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, migrationsThrough(t, "00012_device_approval.sql"))
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name = 'playback_queue'`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d queue tables, %v", count, err)
	}
}
