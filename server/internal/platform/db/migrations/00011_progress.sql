-- +goose Up
-- Only internal/progress writes these tables. item_id and track_id are the
-- library's opaque IDs, not foreign keys, so progress survives rescans and an
-- unplugged drive. An importer may write rows directly with the original
-- timestamps.

-- Where a profile is in a track or book. A spoken position is (track_id,
-- position_ms): the part and the offset within it. For a track, track_id
-- equals item_id. The newest updated_at_ms wins between devices.
CREATE TABLE progress (
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    kind TEXT NOT NULL CHECK (kind IN ('track', 'book')),
    item_id TEXT NOT NULL CHECK (length(item_id) BETWEEN 1 AND 128),
    track_id TEXT NOT NULL CHECK (length(track_id) BETWEEN 1 AND 128),
    position_ms INTEGER NOT NULL CHECK (position_ms >= 0),
    duration_ms INTEGER CHECK (duration_ms >= 0),
    playback_rate REAL NOT NULL DEFAULT 1 CHECK (playback_rate BETWEEN 0.25 AND 4),
    finished_at_ms INTEGER,
    hidden INTEGER NOT NULL DEFAULT 0 CHECK (hidden IN (0, 1)),
    updated_at_ms INTEGER NOT NULL,
    PRIMARY KEY (profile_id, kind, item_id),
    CHECK (kind = 'book' OR track_id = item_id)
) STRICT, WITHOUT ROWID;

CREATE INDEX progress_recent ON progress (profile_id, updated_at_ms DESC);

-- The latest time a profile played each item, newest first.
CREATE TABLE recents (
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    kind TEXT NOT NULL CHECK (kind IN ('track', 'album', 'book')),
    item_id TEXT NOT NULL CHECK (length(item_id) BETWEEN 1 AND 128),
    played_at_ms INTEGER NOT NULL,
    PRIMARY KEY (profile_id, kind, item_id)
) STRICT, WITHOUT ROWID;

CREATE INDEX recents_newest ON recents (profile_id, played_at_ms DESC);

-- +goose Down
-- The supported rollback is restoring the pre-upgrade snapshot.
DROP TABLE recents;
DROP TABLE progress;
