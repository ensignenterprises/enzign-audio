package db

import (
	"path/filepath"
	"testing"
)

func TestSpokenFolderUpgradeAndSnapshotRollback(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "test.db")
	previous := migrationsThrough(t, "00014_spoken_bookmarks.sql")
	old := openWithMigrations(t, path, previous)
	for _, statement := range []string{
		`INSERT INTO server_meta VALUES ('test', 'before')`,
		`INSERT INTO profiles VALUES ('listener', 'Listener', 'listener', 'member', 1, 1)`,
		`INSERT INTO library_roots (id, path, kind) VALUES ('spoken', '/synthetic', 'spoken')`,
		`INSERT INTO library_books VALUES ('folder', 'spoken', 'folder:Writer/Tale'),
            ('old-a', 'spoken', 'file:Writer/Tale/Part 2.m4b'), ('old-b', 'spoken', 'file:Writer/Tale/Part 10.m4b'),
            ('old-c', 'spoken', 'file:Writer/Other/Part 2.m4b'), ('old-d', 'spoken', 'file:Writer/Other/Part 10.m4b'),
            ('solo', 'spoken', 'file:Solo.m4b')`,
		`INSERT INTO library_tracks (id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns, scan_generation,
            title, collection, book_id, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters)
            SELECT 'track-' || id, root_id,
                CASE WHEN id = 'folder' THEN 'Writer/Tale/Part 1.mp3' ELSE substr(group_key, 6) END,
                1, 1, 1, 1, id, id, id, 1000, 'aac', 0, '{}', '{}', '[]' FROM library_books`,
		`INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, finished_at_ms, updated_at_ms) VALUES
            ('listener', 'book', 'folder', 'track-folder', 5, NULL, 1),
            ('listener', 'book', 'old-b', 'track-old-b', 1000, 9, 9)`,
		`INSERT INTO favorites VALUES ('listener', 'book', 'folder', 8), ('listener', 'book', 'old-a', 2)`,
		`INSERT INTO recents VALUES ('listener', 'book', 'folder', 2), ('listener', 'book', 'old-a', 8)`,
		`INSERT INTO spoken_bookmarks VALUES
            ('listener', 'folder', 'same', 'track-folder', 1, '', 'first note', 1, 0),
            ('listener', 'old-a', 'same', 'track-old-a', 2, '', 'second note', 2, 1)`,
		`INSERT INTO playback_queue VALUES ('listener', '{"bookId":"old-b","trackIds":["track-old-b"],"index":0}')`,
	} {
		if _, err := old.ExecContext(ctx, statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}
	upgraded := openWithMigrations(t, path, migrationsThrough(t, "00015_spoken_folders.sql"))
	checkState(t, upgraded, 15, "before")
	check := func(d *DB, query, want string) {
		t.Helper()
		var got string
		if err := d.QueryRowContext(ctx, query).Scan(&got); err != nil || got != want {
			t.Errorf("%s = %q (%v), want %q", query, got, err, want)
		}
	}
	check(upgraded, `SELECT count(*) FROM library_books`, "3")
	check(upgraded, `SELECT book_id || ':' || collection FROM library_tracks WHERE id = 'track-old-b'`, "folder:Tale")
	check(upgraded, `SELECT group_key FROM library_books WHERE id = 'old-c'`, "folder:Writer/Other")
	check(upgraded, `SELECT group_key FROM library_books WHERE id = 'solo'`, "file:Solo.m4b")
	check(upgraded, `SELECT item_id || ':' || track_id || ':' || position_ms FROM progress WHERE finished_at_ms IS NULL`, "folder:track-old-b:1000")
	check(upgraded, `SELECT item_id || ':' || created_at_ms FROM favorites`, "folder:2")
	check(upgraded, `SELECT item_id || ':' || played_at_ms FROM recents`, "folder:8")
	check(upgraded, `SELECT count(DISTINCT id) FROM spoken_bookmarks WHERE book_id = 'folder'`, "2")
	check(upgraded, `SELECT note FROM spoken_bookmarks WHERE book_id = 'folder' AND imported = 1`, "second note")
	check(upgraded, `SELECT json_extract(snapshot, '$.bookId') FROM playback_queue`, "folder")
	check(upgraded, `SELECT book_id FROM library_book_aliases WHERE id = 'old-b'`, "folder")
	if err := upgraded.Close(); err != nil {
		t.Fatal(err)
	}
	snapshots, err := filepath.Glob(filepath.Join(filepath.Dir(path), "backups", "*-v14-to-v15.db"))
	if err != nil || len(snapshots) != 1 {
		t.Fatalf("snapshots = %v, %v", snapshots, err)
	}
	if err := Restore(snapshots[0], path); err != nil {
		t.Fatal(err)
	}
	restored := openWithMigrations(t, path, previous)
	checkState(t, restored, 14, "before")
	check(restored, `SELECT count(*) FROM library_books`, "6")
	check(restored, `SELECT finished_at_ms FROM progress WHERE item_id = 'old-b'`, "9")
	check(restored, `SELECT note FROM spoken_bookmarks WHERE book_id = 'old-a' AND id = 'same'`, "second note")
	check(restored, `SELECT json_extract(snapshot, '$.bookId') FROM playback_queue`, "old-b")
}
