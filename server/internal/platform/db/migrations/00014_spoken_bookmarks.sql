-- +goose Up
-- A temporarily missing file must not erase a reader's notes.
CREATE TABLE spoken_bookmarks (
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    book_id TEXT NOT NULL,
    id TEXT NOT NULL,
    track_id TEXT NOT NULL,
    position_ms INTEGER NOT NULL CHECK (position_ms >= 0),
    label TEXT NOT NULL,
    note TEXT NOT NULL,
    updated_at_ms INTEGER NOT NULL,
    imported INTEGER NOT NULL DEFAULT 0 CHECK (imported IN (0, 1)),
    PRIMARY KEY (profile_id, book_id, id)
) STRICT, WITHOUT ROWID;

-- +goose Down
-- Restore the pre-upgrade snapshot to roll back.
DROP TABLE spoken_bookmarks;
