package db

import (
	"path/filepath"
	"testing"
)

func TestRootSourceMarksExistingRootsManagedAndRestores(t *testing.T) {
	ctx := t.Context()
	previous := migrationsThrough(t, "00007_regroup_albums.sql")
	path := seedVersionOne(t, previous)
	database := openWithMigrations(t, path, previous)
	if _, err := database.ExecContext(ctx, `INSERT INTO library_roots (id, path, kind) VALUES ('music', '/fictional/music', 'music')`); err != nil {
		t.Fatal(err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00008_library_root_source.sql"))
	checkState(t, upgraded, 8, "before")
	var source string
	if err := upgraded.QueryRowContext(ctx, `SELECT source FROM library_roots WHERE id = 'music'`).Scan(&source); err != nil || source != "config" {
		t.Fatalf("existing root source = %q, %v", source, err)
	}
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO library_roots (id, path, kind, source) VALUES ('x', '/fictional/x', 'music', 'guest')`); err == nil {
		t.Fatal("an unknown source was accepted")
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}

	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v7-to-v8.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, previous)
	checkState(t, rolledBack, 7, "before")
	var columns int
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM pragma_table_info('library_roots') WHERE name = 'source'`).
		Scan(&columns); err != nil || columns != 0 {
		t.Fatalf("restored schema has source: %d, %v", columns, err)
	}
}
