package db

import (
	"path/filepath"
	"testing"
)

func TestUpgradeToLibrarySchemaAndRestoreVersionOne(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	upgraded, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = upgraded.Close() })
	checkState(t, upgraded, 2, "before")
	var count int
	if err := upgraded.QueryRowContext(t.Context(), `SELECT count(*) FROM library_tracks`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("new catalog has %d tracks, error %v", count, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v1-to-v2.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, old)
	checkState(t, rolledBack, 1, "before")
	if err := rolledBack.QueryRowContext(t.Context(), `SELECT count(*) FROM sqlite_schema WHERE name GLOB 'library_*'`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored snapshot has %d library objects, error %v", count, err)
	}
}
