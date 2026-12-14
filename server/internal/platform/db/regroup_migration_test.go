package db

import (
	"path/filepath"
	"testing"
)

func TestRegroupAlbumsFlagsOnlyMusicAndRestores(t *testing.T) {
	ctx := t.Context()
	previous := migrationsThrough(t, "00006_home_network.sql")
	path := seedVersionOne(t, previous)
	database := openWithMigrations(t, path, previous)
	for _, statement := range []string{
		`INSERT INTO library_roots (id, path, kind) VALUES ('music', '/fictional/music', 'music'), ('spoken', '/fictional/spoken', 'spoken')`,
		`INSERT INTO library_albums (id, group_key) VALUES ('album', 'fixture')`,
		`INSERT INTO library_books (id, root_id, group_key) VALUES ('book', 'spoken', 'fixture')`,
		`INSERT INTO library_tracks (id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns, scan_generation,
			title, collection, album_id, book_id, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters, file_identity)
			VALUES ('song', 'music', 'song.mp3', 80, 1, 1, 1, 'Test Song', 'Test Album', 'album', NULL, 200, 'mp3', 0, '{}', '{}', '[]', 'id-song'),
			('part', 'spoken', 'part.mp3', 80, 1, 1, 1, 'Test Part', 'Test Book', NULL, 'book', 200, 'mp3', 0, '{}', '{}', '[]', 'id-part')`,
	} {
		if _, err := database.ExecContext(ctx, statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}

	identities := func(database *DB) (song, part string) {
		t.Helper()
		if err := database.QueryRowContext(ctx, `SELECT
			(SELECT file_identity FROM library_tracks WHERE id = 'song'),
			(SELECT file_identity FROM library_tracks WHERE id = 'part')`).Scan(&song, &part); err != nil {
			t.Fatal(err)
		}
		return song, part
	}
	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00007_regroup_albums.sql"))
	checkState(t, upgraded, 7, "before")
	// Flagged tracks keep their identity so they stay playable until rescanned.
	if song, part := identities(upgraded); song != "id-song" || part != "id-part" {
		t.Fatalf("identities after upgrade = %q, %q", song, part)
	}
	var song, part int
	if err := upgraded.QueryRowContext(ctx, `SELECT
		(SELECT needs_reprobe FROM library_tracks WHERE id = 'song'),
		(SELECT needs_reprobe FROM library_tracks WHERE id = 'part')`).Scan(&song, &part); err != nil || song != 1 || part != 0 {
		t.Fatalf("reprobe flags = %d, %d, %v", song, part, err)
	}
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}

	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v6-to-v7.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	rolledBack := openWithMigrations(t, path, previous)
	checkState(t, rolledBack, 6, "before")
	if song, part := identities(rolledBack); song != "id-song" || part != "id-part" {
		t.Fatalf("identities after restore = %q, %q", song, part)
	}
	var columns int
	if err := rolledBack.QueryRowContext(ctx, `SELECT count(*) FROM pragma_table_info('library_tracks')
		WHERE name = 'needs_reprobe'`).Scan(&columns); err != nil || columns != 0 {
		t.Fatalf("restored schema has needs_reprobe: %d, %v", columns, err)
	}
}
