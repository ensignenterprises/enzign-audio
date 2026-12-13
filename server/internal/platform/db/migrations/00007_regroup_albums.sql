-- +goose Up
-- Albums without an album artist now group by folder instead of by each
-- track's artist. The next scan re-reads flagged tracks to regroup them;
-- the flag leaves the playback identity intact so tracks keep playing.
ALTER TABLE library_tracks ADD COLUMN needs_reprobe INTEGER NOT NULL DEFAULT 0 CHECK (needs_reprobe IN (0, 1));
UPDATE library_tracks SET needs_reprobe = 1
WHERE root_id IN (SELECT id FROM library_roots WHERE kind = 'music');

-- +goose Down
-- The supported rollback is restoring the pre-upgrade snapshot.
ALTER TABLE library_tracks DROP COLUMN needs_reprobe;
