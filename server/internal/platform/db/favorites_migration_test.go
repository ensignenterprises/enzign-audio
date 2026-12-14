package db

import (
	"path/filepath"
	"testing"
)

func TestFavoritesFollowTheirProfile(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	database := openWithMigrations(t, path, migrationsThrough(t, "00008_library_root_source.sql"))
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

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00009_favorites.sql"))
	checkState(t, upgraded, 9, "before")
	for _, bad := range []string{
		`INSERT INTO favorites VALUES ('test-profile', 'artist', 'x', 1)`,
		`INSERT INTO favorites VALUES ('test-profile', 'track', '', 1)`,
		`INSERT INTO favorites VALUES ('missing', 'track', 'x', 1)`,
	} {
		if _, err := upgraded.ExecContext(ctx, bad); err == nil {
			t.Errorf("accepted %s", bad)
		}
	}
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO favorites VALUES ('test-profile', 'album', 'not-scanned-yet', 5)`); err != nil {
		t.Fatalf("a favorite need not be in the library: %v", err)
	}
	if _, err := upgraded.ExecContext(ctx, `DELETE FROM profiles WHERE id = 'test-profile'`); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := upgraded.QueryRowContext(ctx, `SELECT count(*) FROM favorites`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("favorites after deleting the profile = %d, %v", count, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v8-to-v9.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, migrationsThrough(t, "00008_library_root_source.sql"))
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name = 'favorites'`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d favorites tables, %v", count, err)
	}
}
