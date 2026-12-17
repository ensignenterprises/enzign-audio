-- +goose Up
CREATE TABLE library_book_aliases (
    id TEXT PRIMARY KEY NOT NULL,
    book_id TEXT NOT NULL REFERENCES library_books (id) ON DELETE CASCADE
) STRICT;
CREATE INDEX library_book_aliases_book ON library_book_aliases (book_id);

-- Each old file group contains one M4B. Walk its relative path to find
-- the parent. M4Bs immediately inside a configured root stay standalone.
CREATE TEMP TABLE spoken_folder_files AS
WITH RECURSIVE paths(id, root_id, folder, label, rest) AS (
    SELECT b.id, b.root_id, '', '', t.relative_path
    FROM library_books b JOIN library_tracks t ON t.book_id = b.id
    WHERE b.group_key LIKE 'file:%' AND instr(t.relative_path, '/') > 0
    UNION ALL
    SELECT id, root_id,
        folder || CASE WHEN folder = '' THEN '' ELSE '/' END || substr(rest, 1, instr(rest, '/') - 1),
        substr(rest, 1, instr(rest, '/') - 1),
        substr(rest, instr(rest, '/') + 1)
    FROM paths WHERE instr(rest, '/') > 0
)
SELECT id, root_id, 'folder:' || folder AS group_key, label
FROM paths WHERE instr(rest, '/') = 0;
CREATE UNIQUE INDEX spoken_folder_files_id ON spoken_folder_files (id);
CREATE INDEX spoken_folder_files_group ON spoken_folder_files (root_id, group_key);

-- Reuse the existing folder ID, or promote an existing file ID.
UPDATE library_books AS b
SET group_key = (SELECT group_key FROM spoken_folder_files WHERE id = b.id)
WHERE id IN (
    SELECT min(f.id) FROM spoken_folder_files f
    WHERE NOT EXISTS (
        SELECT 1 FROM library_books g WHERE g.root_id = f.root_id AND g.group_key = f.group_key
    )
    GROUP BY f.root_id, f.group_key
);

INSERT INTO library_book_aliases (id, book_id)
SELECT f.id, b.id FROM spoken_folder_files f
JOIN library_books b USING (root_id, group_key)
WHERE f.id <> b.id;

UPDATE library_tracks AS t SET
    book_id = coalesce((SELECT book_id FROM library_book_aliases WHERE id = t.book_id), book_id),
    collection = coalesce(nullif(json_extract(normalized_tags, '$.Album'), ''),
        (SELECT label FROM spoken_folder_files WHERE id = t.book_id))
WHERE book_id IN (SELECT id FROM spoken_folder_files);

-- Preserve per-profile references. When several positions collapse into one,
-- keep the newest part/offset. A completed standalone part can now lead to
-- further audio, so leave that position available in Continue Listening.
UPDATE progress SET finished_at_ms = NULL
WHERE kind = 'book' AND item_id IN (SELECT id FROM spoken_folder_files)
AND (SELECT count(*) FROM library_tracks WHERE book_id = coalesce(
    (SELECT book_id FROM library_book_aliases WHERE id = progress.item_id), progress.item_id)) > 1;

INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, duration_ms,
    playback_rate, finished_at_ms, hidden, updated_at_ms)
SELECT p.profile_id, p.kind, a.book_id, p.track_id, p.position_ms, p.duration_ms,
    p.playback_rate, p.finished_at_ms, p.hidden, p.updated_at_ms
FROM progress p JOIN library_book_aliases a ON a.id = p.item_id WHERE p.kind = 'book'
ORDER BY p.item_id
ON CONFLICT (profile_id, kind, item_id) DO UPDATE SET track_id = excluded.track_id,
    position_ms = excluded.position_ms, duration_ms = excluded.duration_ms,
    playback_rate = excluded.playback_rate, finished_at_ms = excluded.finished_at_ms,
    hidden = excluded.hidden, updated_at_ms = excluded.updated_at_ms
WHERE excluded.updated_at_ms > progress.updated_at_ms;

INSERT INTO favorites (profile_id, kind, item_id, created_at_ms)
SELECT f.profile_id, f.kind, a.book_id, f.created_at_ms
FROM favorites f JOIN library_book_aliases a ON a.id = f.item_id WHERE f.kind = 'book'
ON CONFLICT (profile_id, kind, item_id) DO UPDATE SET created_at_ms = min(favorites.created_at_ms, excluded.created_at_ms);

INSERT INTO recents (profile_id, kind, item_id, played_at_ms)
SELECT r.profile_id, r.kind, a.book_id, r.played_at_ms
FROM recents r JOIN library_book_aliases a ON a.id = r.item_id WHERE r.kind = 'book'
ON CONFLICT (profile_id, kind, item_id) DO UPDATE SET played_at_ms = max(recents.played_at_ms, excluded.played_at_ms);

-- A bookmark ID is scoped to its book. Give an archived bookmark a new ID
-- if its old ID is already used in the destination book.
INSERT INTO spoken_bookmarks (profile_id, book_id, id, track_id, position_ms, label, note, updated_at_ms, imported)
SELECT m.profile_id, a.book_id,
    CASE WHEN count(*) OVER (PARTITION BY m.profile_id, a.book_id, m.id) > 1 OR EXISTS (
        SELECT 1 FROM spoken_bookmarks b WHERE b.profile_id = m.profile_id AND b.book_id = a.book_id AND b.id = m.id
    ) THEN lower(hex(randomblob(16))) ELSE m.id END,
    m.track_id, m.position_ms, m.label, m.note, m.updated_at_ms, m.imported
FROM spoken_bookmarks m JOIN library_book_aliases a ON a.id = m.book_id;

UPDATE playback_queue AS q SET snapshot = json_set(snapshot, '$.bookId',
    (SELECT book_id FROM library_book_aliases WHERE id = json_extract(q.snapshot, '$.bookId')))
WHERE json_extract(snapshot, '$.bookId') IN (SELECT id FROM library_book_aliases);

DELETE FROM progress WHERE kind = 'book' AND item_id IN (SELECT id FROM library_book_aliases);
DELETE FROM favorites WHERE kind = 'book' AND item_id IN (SELECT id FROM library_book_aliases);
DELETE FROM recents WHERE kind = 'book' AND item_id IN (SELECT id FROM library_book_aliases);
DELETE FROM spoken_bookmarks WHERE book_id IN (SELECT id FROM library_book_aliases);
DELETE FROM library_books WHERE id IN (SELECT id FROM library_book_aliases);
DROP TABLE spoken_folder_files;

-- +goose Down
-- Restore the pre-upgrade snapshot to undo regrouping and restore the old IDs.
SELECT 1;
