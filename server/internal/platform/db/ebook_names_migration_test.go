package db

import (
	"path/filepath"
	"testing"
)

func TestEbookFileNamesKeepSavedPlaces(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	database := openWithMigrations(t, path, migrationsThrough(t, "00016_library_placements.sql"))
	for _, statement := range []string{
		`INSERT INTO server_meta (key, value) VALUES ('test', 'before')`,
		`INSERT INTO profiles VALUES ('test-profile', 'Test Member', 'test member', 'member', 1, 1)`,
		`INSERT INTO ebook_reading VALUES ('test-profile', 'b', 3, '{"chapter":5}')`,
	} {
		if _, err := database.ExecContext(ctx, statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00017_ebook_file_names.sql"))
	checkState(t, upgraded, 17, "before")
	var chapter int
	var unnamed bool
	if err := upgraded.QueryRowContext(ctx, `SELECT state ->> 'chapter', filename IS NULL FROM ebook_reading
		WHERE ebook_id = 'b' AND revision = 3`).Scan(&chapter, &unnamed); err != nil || chapter != 5 || !unnamed {
		t.Fatalf("place after the upgrade = %d, unnamed %v, %v", chapter, unnamed, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v16-to-v17.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, migrationsThrough(t, "00016_library_placements.sql"))
	if err := rolledBack.QueryRowContext(ctx, `SELECT state ->> 'chapter' FROM ebook_reading WHERE ebook_id = 'b'`).Scan(&chapter); err != nil || chapter != 5 {
		t.Fatalf("place after rolling back = %d, %v", chapter, err)
	}
}
