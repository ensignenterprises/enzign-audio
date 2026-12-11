package db

import (
	"path/filepath"
	"strings"
	"testing"
)

func TestUpgradeToProfilesAndRestoreMediaSchema(t *testing.T) {
	ctx := t.Context()
	previous := migrationsThrough(t, "00003_media.sql")
	path := filepath.Join(t.TempDir(), "test.db")
	database := openWithMigrations(t, path, previous)
	for _, statement := range []string{
		`INSERT INTO server_meta (key, value) VALUES ('test', 'before')`,
		`INSERT INTO library_roots (id, path, kind) VALUES ('root', '/fictional', 'music')`,
	} {
		if _, err := database.ExecContext(ctx, statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00004_profiles.sql"))
	checkState(t, upgraded, 4, "before")
	var count int
	if err := upgraded.QueryRowContext(ctx, `SELECT count(*) FROM profiles`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("new profiles table has %d rows, error %v", count, err)
	}
	if _, err := upgraded.ExecContext(ctx, `INSERT INTO profiles VALUES ('test-profile', 'Test Owner', 'test owner', 'admin', 1, 1)`); err != nil {
		t.Fatal(err)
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
	rolledBack := openWithMigrations(t, path, previous)
	checkState(t, rolledBack, 3, "before")
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_schema WHERE name = 'profiles'`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("restored database has %d profiles tables, error %v", count, err)
	}
	var root string
	if err := rolledBack.QueryRowContext(ctx, `SELECT path FROM library_roots WHERE id = 'root'`).Scan(&root); err != nil || root != "/fictional" {
		t.Fatalf("restored root = %q, %v", root, err)
	}
}

func TestProfilesSchemaConstraints(t *testing.T) {
	database := openWithMigrations(t, filepath.Join(t.TempDir(), "test.db"), migrationsThrough(t, "00004_profiles.sql"))
	ctx := t.Context()
	const insert = `INSERT INTO profiles (id, display_name, name_key, role, created_at_ms, updated_at_ms) VALUES (?, ?, ?, ?, 1, 1)`
	if _, err := database.ExecContext(ctx, insert, "test-owner", "Test Owner", "test owner", "admin"); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		label string
		name  any
		key   string
		role  string
	}{
		{"null name", nil, "null", "member"},
		{"empty name", "", "empty", "member"},
		{"untrimmed name", "\tFixture\u3000", "fixture", "member"},
		{"overlong name", strings.Repeat("猫", 65), "long", "member"},
		{"embedded NUL", "fixture\x00name", "nul", "member"},
		{"duplicate name key", "TEST OWNER", "test owner", "member"},
		{"invalid role", "Fixture", "fixture", "guest"},
	} {
		if _, err := database.ExecContext(ctx, insert, "test-member", tc.name, tc.key, tc.role); err == nil {
			t.Fatalf("accepted %s", tc.label)
		}
	}
}
