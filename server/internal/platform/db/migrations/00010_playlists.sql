-- +goose Up
-- Only internal/playlists writes these tables. A playlist belongs to one
-- profile. Items are tracks by the library's opaque ID, not foreign keys,
-- so a playlist keeps its order across rescans and an unplugged drive.
-- An importer may write rows directly with the original timestamps.
CREATE TABLE playlists (
    id TEXT PRIMARY KEY NOT NULL,
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    -- Validated by the service (1 to 100 characters, no control characters).
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    created_at_ms INTEGER NOT NULL,
    updated_at_ms INTEGER NOT NULL
) STRICT;

CREATE INDEX playlists_profile ON playlists (profile_id);

-- Positions are dense from 0. The same track may appear more than once;
-- id tells the copies apart.
CREATE TABLE playlist_items (
    id TEXT PRIMARY KEY NOT NULL,
    playlist_id TEXT NOT NULL REFERENCES playlists (id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position >= 0),
    track_id TEXT NOT NULL CHECK (length(track_id) BETWEEN 1 AND 128),
    added_at_ms INTEGER NOT NULL,
    UNIQUE (playlist_id, position)
) STRICT;

-- +goose Down
-- The supported rollback is restoring the pre-upgrade snapshot.
DROP TABLE playlist_items;
DROP TABLE playlists;
