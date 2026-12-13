-- +goose Up
-- Albums without an album artist now group by folder instead of by each
-- track's artist. Clearing the stored identity makes the next scan re-read
-- music tracks so existing albums are regrouped.
UPDATE library_tracks SET file_identity = ''
WHERE root_id IN (SELECT id FROM library_roots WHERE kind = 'music');

-- +goose Down
-- Nothing to undo: the next scan restores every file identity.
SELECT 1;
