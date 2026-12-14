package db

import (
	"path/filepath"
	"testing"
)

func TestProgressFollowsItsProfile(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	database := openWithMigrations(t, path, migrationsThrough(t, "00010_playlists.sql"))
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

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00011_progress.sql"))
	checkState(t, upgraded, 11, "before")
	for _, ok := range []string{
		`INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, updated_at_ms) VALUES ('test-profile', 'book', 'b', 'part', 5, 1)`,
		`INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, playback_rate, updated_at_ms) VALUES ('test-profile', 'track', 't', 't', 5, 1.5, 1)`,
		`INSERT INTO recents VALUES ('test-profile', 'album', 'a', 1)`,
	} {
		if _, err := upgraded.ExecContext(ctx, ok); err != nil {
			t.Fatalf("%s: %v", ok, err)
		}
	}
	for _, bad := range []string{
		`INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, updated_at_ms) VALUES ('test-profile', 'track', 'x', 'y', 5, 1)`,
		`INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, updated_at_ms) VALUES ('test-profile', 'book', 'c', 'p', -1, 1)`,
		`INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, playback_rate, updated_at_ms) VALUES ('test-profile', 'book', 'd', 'p', 1, 9, 1)`,
		`INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, updated_at_ms) VALUES ('test-profile', 'album', 'e', 'e', 1, 1)`,
		`INSERT INTO recents VALUES ('test-profile', 'artist', 'a', 1)`,
		`INSERT INTO recents VALUES ('missing', 'album', 'a', 1)`,
	} {
		if _, err := upgraded.ExecContext(ctx, bad); err == nil {
			t.Errorf("accepted %s", bad)
		}
	}
	if _, err := upgraded.ExecContext(ctx, `DELETE FROM profiles WHERE id = 'test-profile'`); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := upgraded.QueryRowContext(ctx, `SELECT (SELECT count(*) FROM progress) + (SELECT count(*) FROM recents)`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("rows after deleting the profile = %d, %v", count, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v10-to-v11.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, migrationsThrough(t, "00010_playlists.sql"))
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name IN ('progress', 'recents')`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d progress tables, %v", count, err)
	}
}
