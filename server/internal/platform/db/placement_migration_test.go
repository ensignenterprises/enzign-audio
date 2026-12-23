package db

import (
	"path/filepath"
	"testing"
)

func TestPlacementsFollowTheirFolderAndRollBack(t *testing.T) {
	ctx := t.Context()
	previous := migrationsThrough(t, "00015_ebook_reading.sql")
	path := seedVersionOne(t, previous)
	database := openWithMigrations(t, path, previous)
	if _, err := database.ExecContext(ctx, `INSERT INTO library_roots (id, path, kind) VALUES ('music', '/fictional/music', 'music')`); err != nil {
		t.Fatal(err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00016_library_placements.sql"))
	checkState(t, upgraded, 16, "before")
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO library_placements VALUES ('music', 'a.mp3', 'spoken', '', 'album')`); err != nil {
		t.Fatal(err)
	}
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO library_placements VALUES ('music', 'b.mp3', 'video', '', 'album')`); err == nil {
		t.Fatal("an unknown kind was accepted")
	}
	if _, err := upgraded.ExecContext(ctx, `DELETE FROM library_roots WHERE id = 'music'`); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := upgraded.QueryRowContext(ctx, `SELECT count(*) FROM library_placements`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("rows after removing the folder = %d, %v", count, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}

	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v15-to-v16.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, previous)
	checkState(t, rolledBack, 15, "before")
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name = 'library_placements'`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d placement tables, %v", count, err)
	}
}
