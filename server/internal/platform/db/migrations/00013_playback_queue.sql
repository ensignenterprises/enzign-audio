-- +goose Up
CREATE TABLE playback_queue (
    profile_id TEXT PRIMARY KEY REFERENCES profiles (id) ON DELETE CASCADE,
    snapshot TEXT NOT NULL CHECK (json_valid(snapshot))
) STRICT, WITHOUT ROWID;

-- +goose Down
-- Restore the pre-upgrade snapshot to roll back.
DROP TABLE playback_queue;
