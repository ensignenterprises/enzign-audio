package db

import (
	"path/filepath"
	"testing"
)

func TestPlaylistsFollowTheirProfile(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	database := openWithMigrations(t, path, migrationsThrough(t, "00009_favorites.sql"))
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

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00010_playlists.sql"))
	checkState(t, upgraded, 10, "before")
	for _, ok := range []string{
		`INSERT INTO playlists VALUES ('list', 'test-profile', 'Test List', 1, 1)`,
		`INSERT INTO playlist_items VALUES ('a', 'list', 0, 'track', 1)`,
		`INSERT INTO playlist_items VALUES ('b', 'list', 1, 'track', 1)`,
	} {
		if _, err := upgraded.ExecContext(ctx, ok); err != nil {
			t.Fatalf("%s: %v", ok, err)
		}
	}
	for _, bad := range []string{
		`INSERT INTO playlists VALUES ('x', 'missing', 'Test', 1, 1)`,
		`INSERT INTO playlists VALUES ('y', 'test-profile', '', 1, 1)`,
		`INSERT INTO playlist_items VALUES ('c', 'list', 1, 'track', 1)`,
		`INSERT INTO playlist_items VALUES ('d', 'list', -1, 'track', 1)`,
	} {
		if _, err := upgraded.ExecContext(ctx, bad); err == nil {
			t.Errorf("accepted %s", bad)
		}
	}
	if _, err := upgraded.ExecContext(ctx, `DELETE FROM profiles WHERE id = 'test-profile'`); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := upgraded.QueryRowContext(ctx, `SELECT (SELECT count(*) FROM playlists) + (SELECT count(*) FROM playlist_items)`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("rows after deleting the profile = %d, %v", count, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v9-to-v10.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, migrationsThrough(t, "00009_favorites.sql"))
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name LIKE 'playlist%'`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d playlist objects, %v", count, err)
	}
}
