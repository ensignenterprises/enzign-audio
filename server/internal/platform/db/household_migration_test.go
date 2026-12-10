package db

import (
	"path/filepath"
	"testing"
)

func TestUpgradeToHouseholdSchemaAndRestoreVersionThree(t *testing.T) {
	old := migrationsUpTo(t, 3)
	path := seedVersionOne(t, old)
	library := openWithMigrations(t, path, old)
	if _, err := library.ExecContext(t.Context(), `INSERT INTO library_roots VALUES ('fixture-root', 'synthetic-music', 'music')`); err != nil {
		t.Fatal(err)
	}
	if err := library.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = upgraded.Close() })
	checkState(t, upgraded, 4, "before")
	checkHouseholdUpgradeLibraryRoot(t, upgraded)
	var profiles, devices int
	if err := upgraded.QueryRowContext(t.Context(), `SELECT (SELECT count(*) FROM profiles), (SELECT count(*) FROM devices)`).
		Scan(&profiles, &devices); err != nil || profiles != 0 || devices != 0 {
		t.Fatalf("expected empty household after upgrade, found %d profiles and %d devices, error %v", profiles, devices, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}

	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v3-to-v4.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, old)
	checkState(t, rolledBack, 3, "before")
	checkHouseholdUpgradeLibraryRoot(t, rolledBack)
	var tables int
	if err := rolledBack.QueryRowContext(t.Context(), `SELECT count(*) FROM sqlite_schema WHERE name IN ('profiles', 'devices')`).
		Scan(&tables); err != nil || tables != 0 {
		t.Fatalf("restored snapshot has %d household tables, error %v", tables, err)
	}
}

func checkHouseholdUpgradeLibraryRoot(t *testing.T, database *DB) {
	t.Helper()
	var path, kind string
	err := database.QueryRowContext(t.Context(), `SELECT path, kind FROM library_roots WHERE id = 'fixture-root'`).Scan(&path, &kind)
	if err != nil || path != "synthetic-music" || kind != "music" {
		t.Fatalf("library root = %q %q, error %v", path, kind, err)
	}
}
