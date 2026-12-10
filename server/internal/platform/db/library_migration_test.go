package db

import (
	"io/fs"
	"path/filepath"
	"testing"
	"testing/fstest"
)

func TestUpgradeToLibrarySchemaAndRestoreVersionOne(t *testing.T) {
	old, _ := testMigrations(t)
	path := seedVersionOne(t, old)
	upgraded, err := open(path, libraryMigrations(t))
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

func libraryMigrations(t *testing.T) fs.FS {
	t.Helper()
	source := fstest.MapFS{}
	for _, migration := range []string{"00001_server_meta.sql", "00002_library.sql"} {
		data, err := migrations.ReadFile("migrations/" + migration)
		if err != nil {
			t.Fatal(err)
		}
		source[migration] = &fstest.MapFile{Data: data}
	}
	return source
}

func TestUpgradeToMediaSchemaAndRestoreLibraryCatalog(t *testing.T) {
	previous := libraryMigrations(t)
	path := seedVersionOne(t, previous)
	database := openWithMigrations(t, path, previous)
	for _, statement := range []string{
		`INSERT INTO library_roots (id, path, kind) VALUES ('root', '/fictional', 'music')`,
		`INSERT INTO library_albums (id, group_key) VALUES ('album', 'fixture')`,
		`INSERT INTO library_tracks (id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns,
			scan_generation, title, collection, album_id, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters)
			VALUES ('track', 'root', 'fixture.mp3', 80, 1, 1, 1, 'Test Song', 'Test Album', 'album', 200, 'mp3', 0, '{}', '{}', '[]')`,
	} {
		if _, err := database.ExecContext(t.Context(), statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}

	upgraded, err := open(path, migrationsUpTo(t, 3))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = upgraded.Close() })
	checkState(t, upgraded, 3, "before")
	var container, identity string
	var audioStream int
	if err := upgraded.QueryRowContext(t.Context(), `SELECT container, file_identity, audio_stream
		FROM library_tracks WHERE id = 'track'`).Scan(&container, &identity, &audioStream); err != nil ||
		container != "" || identity != "" || audioStream != 0 {
		t.Fatalf("legacy media metadata = %q, %q, %d, %v", container, identity, audioStream, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}

	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v2-to-v3.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, previous)
	checkState(t, rolledBack, 2, "before")
	var title string
	if err := rolledBack.QueryRowContext(t.Context(), `SELECT title FROM library_tracks
		WHERE id = 'track'`).Scan(&title); err != nil || title != "Test Song" {
		t.Fatalf("restored track = %q, %v", title, err)
	}
}

// migrationsUpTo returns the first n embedded migrations, so an upgrade test
// keeps testing its own version step as later migrations are added.
func migrationsUpTo(t *testing.T, n int) fs.FS {
	t.Helper()
	entries, err := fs.ReadDir(migrations, "migrations")
	if err != nil {
		t.Fatal(err)
	}
	source := fstest.MapFS{}
	for _, entry := range entries[:n] {
		data, err := migrations.ReadFile("migrations/" + entry.Name())
		if err != nil {
			t.Fatal(err)
		}
		source[entry.Name()] = &fstest.MapFile{Data: data}
	}
	return source
}
