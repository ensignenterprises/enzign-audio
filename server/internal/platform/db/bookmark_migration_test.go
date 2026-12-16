package db

import (
	"path/filepath"
	"testing"
)

func TestBookmarksFollowTheirProfile(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	database := openWithMigrations(t, path, migrationsThrough(t, "00013_playback_queue.sql"))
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

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00014_spoken_bookmarks.sql"))
	checkState(t, upgraded, 14, "before")
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO spoken_bookmarks VALUES ('test-profile', 'b', 'id', 't', 10, 'a', 'b', 1, 0)`); err != nil {
		t.Fatal(err)
	}
	if _, err := upgraded.ExecContext(ctx, `DELETE FROM profiles WHERE id = 'test-profile'`); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := upgraded.QueryRowContext(ctx, `SELECT count(*) FROM spoken_bookmarks`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("rows after deleting the profile = %d, %v", count, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v13-to-v14.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, migrationsThrough(t, "00013_playback_queue.sql"))
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name = 'spoken_bookmarks'`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d bookmark tables, %v", count, err)
	}
}
