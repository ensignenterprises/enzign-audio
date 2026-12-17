-- +goose Up
-- Keep notes for missing versions, even when the shelf is offline.
CREATE TABLE ebook_reading (
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    ebook_id TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK (revision > 0),
    state TEXT NOT NULL CHECK (json_valid(state)),
    PRIMARY KEY (profile_id, ebook_id)
) STRICT, WITHOUT ROWID;

-- +goose Down
-- Restore the pre-upgrade snapshot to roll back.
DROP TABLE ebook_reading;
