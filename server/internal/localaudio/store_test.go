package localaudio

import (
	"crypto/sha256"
	"database/sql"
	_ "embed"
	"encoding/hex"
	"os"
	"path/filepath"
	"strconv"
	"testing"
)

//go:embed testdata/schema.sql
var schema string

// household is a synthetic Local Audio install and the library it moved to.
type household struct {
	db      string  // Local Audio's app.db
	library string  // the folder Local Audio saw as /media
	tracks  []Track // this server's index of that folder
}

func sum(b []byte) string {
	s := sha256.Sum256(b)
	return hex.EncodeToString(s[:])
}

// newHousehold builds a Local Audio database at the given schema version.
// Files: 01 stays put (path match), 02 moved (content match), x was
// re-encoded and moved (tag match), y is gone, and the story has two parts.
func newHousehold(t *testing.T, version int) household {
	t.Helper()
	dir := t.TempDir()
	h := household{db: filepath.Join(dir, "app.db"), library: filepath.Join(dir, "library")}
	files := map[string][]byte{
		"Music/Album/01.flac":    []byte("one"),
		"Moved/02.flac":          []byte("two!"),
		"Renamed/x.m4a":          []byte("re-encoded"),
		"Stories/Book/part1.m4a": []byte("part one"),
		"Stories/Book/part2.m4a": []byte("part two"),
	}
	for rel, data := range files {
		p := filepath.Join(h.library, filepath.FromSlash(rel))
		if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, data, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	lib := func(rel string) string { return filepath.Join(h.library, filepath.FromSlash(rel)) }
	h.tracks = []Track{
		{ID: "t1", Path: lib("Music/Album/01.flac"), AlbumID: "albA", Size: 3, DurationMS: 60000, Title: "One", Artist: "Band", Collection: "Album"},
		{ID: "t2", Path: lib("Moved/02.flac"), AlbumID: "albA", Size: 4, DurationMS: 70000, Title: "Two (retagged)", Artist: "Band", Collection: "Album"},
		{ID: "t3", Path: lib("Renamed/x.m4a"), AlbumID: "albB", Size: 10, DurationMS: 81500, Title: "  ex ", Artist: "SOLO", Collection: "Other"},
		{ID: "s1", Path: lib("Stories/Book/part1.m4a"), BookID: "bk", Size: 8, DurationMS: 1000, Title: "Part 1", Collection: "Book"},
		{ID: "s2", Path: lib("Stories/Book/part2.m4a"), BookID: "bk", Size: 8, DurationMS: 1000, Title: "Part 2", Collection: "Book"},
	}

	db, err := sql.Open("sqlite", h.db)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = db.Close() }()
	stmts := []string{schema}
	for v := 1; v <= version; v++ {
		stmts = append(stmts, "INSERT INTO goose_db_version (version_id, is_applied) VALUES ("+strconv.Itoa(v)+", 1)")
	}
	stmts = append(stmts, `
INSERT INTO app_user (id, username, password_hash, password_salt, argon2_time, argon2_memory, argon2_threads, argon2_keylen, created_at_ms, role, theme) VALUES
 ('u1', 'Rain', x'00', x'00', 1, 1, 1, 32, 1, 'admin', 'warm'),
 ('u2', 'Mom', x'00', x'00', 1, 1, 1, 32, 2, 'listener', 'dark'),
 ('u3', 'guest-7', x'00', x'00', 1, 1, 1, 32, 3, 'guest', 'warm');
INSERT INTO library_root (id, name, path, mode, watch_mode, created_at_ms, kind) VALUES ('r1', 'Library', '/media', 'readonly', 'auto', 1, 'auto');
INSERT INTO asset (id, root_id, rel_path, size_bytes, mtime_ns, status, media_kind, duration_ms, created_at_ms, updated_at_ms) VALUES
 ('a1', 'r1', 'Music/Album/01.flac', 3, 1, 'present', 'music', 60000, 1, 1),
 ('a2', 'r1', 'Music/Album/02.flac', 4, 1, 'present', 'music', 70000, 1, 1),
 ('a3', 'r1', 'Music/Other/x.mp3', 99, 1, 'present', 'music', 80000, 1, 1),
 ('a4', 'r1', 'Music/Gone/y.mp3', 5, 1, 'present', 'music', 1000, 1, 1),
 ('p1', 'r1', 'Stories/Book/part1.m4a', 8, 1, 'present', 'spoken', 1000, 1, 1),
 ('p2', 'r1', 'Stories/Book/part2.m4a', 8, 1, 'present', 'spoken', 1000, 1, 1);
INSERT INTO asset_hash (asset_id, kind, schema_version, algorithm, digest, computed_at_ms) VALUES
 ('a1', 'file_sha256_v1', 1, 'sha256', '`+sum([]byte("one"))+`', 1),
 ('a2', 'file_sha256_v1', 1, 'sha256', '`+sum([]byte("two!"))+`', 1),
 ('a3', 'file_sha256_v1', 1, 'sha256', '`+sum([]byte("original x"))+`', 1);
INSERT INTO artist (id, name, normalized_name, created_at_ms) VALUES ('ar1', 'Band', 'band', 1), ('ar2', 'Solo', 'solo', 1);
INSERT INTO recording (id, title, normalized_title, duration_ms, created_at_ms, updated_at_ms) VALUES
 ('rec1', 'One', 'one', 60000, 1, 1), ('rec2', 'Two', 'two', 70000, 1, 1),
 ('rec3', 'Ex', 'ex', 80000, 1, 1), ('rec4', 'Why', 'why', 1000, 1, 1);
INSERT INTO recording_artist (recording_id, artist_id, role, ordinal) VALUES
 ('rec1', 'ar1', 'performer', 0), ('rec2', 'ar1', 'performer', 0), ('rec3', 'ar2', 'performer', 0), ('rec4', 'ar2', 'performer', 0);
INSERT INTO release_group (id, title, normalized_title, created_at_ms, updated_at_ms) VALUES
 ('rel1', 'Album', 'album', 1, 1), ('rel2', 'Other', 'other', 1, 1);
INSERT INTO release_track (id, release_id, recording_id, ordinal) VALUES
 ('rt1', 'rel1', 'rec1', 1), ('rt2', 'rel1', 'rec2', 2), ('rt3', 'rel2', 'rec3', 1), ('rt4', 'rel2', 'rec4', 2);
INSERT INTO recording_asset (recording_id, asset_id, relationship, preferred) VALUES
 ('rec1', 'a1', 'primary', 1), ('rec2', 'a2', 'primary', 1), ('rec3', 'a3', 'primary', 1), ('rec4', 'a4', 'primary', 1);
INSERT INTO spoken_work (id, title, normalized_title, created_at_ms, updated_at_ms) VALUES ('w1', 'Book', 'book', 1, 1);
INSERT INTO spoken_edition (id, work_id, duration_ms, created_at_ms, updated_at_ms) VALUES ('ed1', 'w1', 2000, 1, 1);
INSERT INTO edition_asset (id, edition_id, asset_id, ordinal, global_start_ms, global_end_ms, asset_start_ms, asset_end_ms) VALUES
 ('e1', 'ed1', 'p1', 1, 0, 1000, 0, 1000), ('e2', 'ed1', 'p2', 2, 1000, 2000, 0, 1000);
INSERT INTO favorite (user_id, media_kind, media_item_id, created_at_ms) VALUES
 ('u1', 'recording', 'rec1', 10), ('u1', 'release', 'rel1', 11), ('u1', 'spoken_edition', 'ed1', 12),
 ('u1', 'artist', 'ar1', 13), ('u1', 'recording', 'rec4', 14), ('u3', 'recording', 'rec1', 15);
INSERT INTO playlist (id, user_id, name, created_at_ms, updated_at_ms) VALUES ('pl1', 'u1', '=Road', 20, 21);
INSERT INTO playlist_item (id, playlist_id, ordinal, media_kind, media_item_id) VALUES
 ('i1', 'pl1', 0, 'recording', 'rec4'), ('i2', 'pl1', 1, 'recording', 'rec2'), ('i3', 'pl1', 2, 'recording', 'rec1');
INSERT INTO playback_progress (user_id, media_kind, media_item_id, position_ms, duration_ms, state, playback_rate, hidden, updated_at_ms, finished_at_ms) VALUES
 ('u1', 'spoken_edition', 'ed1', 1500, 2000, 'in_progress', 1.25, 0, 30, NULL),
 ('u1', 'recording', 'rec3', 80000, 80000, 'finished', 1, 1, 31, 31);
INSERT INTO bookmark (id, user_id, media_kind, media_item_id, position_ms, label, note, created_at_ms) VALUES
 ('b1', 'u1', 'spoken_edition', 'ed1', 250, 'Start', NULL, 40);
INSERT INTO play_history (user_id, media_kind, media_item_id, played_at_ms) VALUES ('u2', 'recording', 'rec1', 50);`)
	for _, s := range stmts {
		if _, err := db.Exec(s); err != nil {
			t.Fatalf("build Local Audio fixture: %v", err)
		}
	}
	return h
}

// exec changes a household's Local Audio database, for one test's case.
func (h household) exec(t *testing.T, stmt string) {
	t.Helper()
	db, err := sql.Open("sqlite", h.db)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = db.Close() }()
	if _, err := db.Exec(stmt); err != nil {
		t.Fatal(err)
	}
}
