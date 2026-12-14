-- +goose Up
-- Only internal/favorites writes this table. item_id is the library's opaque
-- track, album or book ID. It is not a foreign key: a favorite outlives a
-- rescan or an unplugged drive and shows again when its item returns. An
-- importer may write rows directly with the original created_at_ms.
CREATE TABLE favorites (
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    kind TEXT NOT NULL CHECK (kind IN ('track', 'album', 'book')),
    item_id TEXT NOT NULL CHECK (length(item_id) BETWEEN 1 AND 128),
    created_at_ms INTEGER NOT NULL,
    PRIMARY KEY (profile_id, kind, item_id)
) STRICT, WITHOUT ROWID;

CREATE INDEX favorites_newest ON favorites (profile_id, created_at_ms DESC);

-- +goose Down
-- The supported rollback is restoring the pre-upgrade snapshot.
DROP TABLE favorites;
