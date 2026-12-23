-- +goose Up
-- Files that someone moved to the other kind of shelf than their folder's.
-- They are kept apart from library_tracks, so that a scan which misses a file
-- does not forget where it belongs.
CREATE TABLE library_placements (
    root_id TEXT NOT NULL REFERENCES library_roots (id) ON DELETE CASCADE,
    relative_path TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('music', 'spoken')),
    -- Files with the same story are its parts. Empty for a story of one file.
    story TEXT NOT NULL,
    -- The album or book the file came from. It is kept while it is empty, so
    -- that favorites and listening positions still fit when the file returns.
    home TEXT NOT NULL,
    PRIMARY KEY (root_id, relative_path)
) STRICT, WITHOUT ROWID;

-- +goose Down
-- Restore the pre-upgrade snapshot to roll back.
DROP TABLE library_placements;
