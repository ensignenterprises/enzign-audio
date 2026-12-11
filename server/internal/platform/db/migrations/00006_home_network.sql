-- +goose Up
-- LAN and tailcat share a device row. A LAN-only device has no node key.
ALTER TABLE devices RENAME TO devices_v5;

CREATE TABLE devices (
    id TEXT PRIMARY KEY NOT NULL,
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    node_key TEXT UNIQUE CHECK (length(node_key) = 72 AND node_key GLOB 'nodekey:*'),
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 64),
    paired_at_ms INTEGER NOT NULL,
    lan_digest BLOB UNIQUE CHECK (length(lan_digest) = 32),
    CHECK (node_key IS NOT NULL OR lan_digest IS NOT NULL)
) STRICT;

INSERT INTO devices (id, profile_id, node_key, name, paired_at_ms)
SELECT id, profile_id, node_key, name, paired_at_ms FROM devices_v5;

DROP TABLE devices_v5;
CREATE INDEX devices_profile ON devices (profile_id);

-- Keep the key stable as the certificate is reissued with the current LAN IP.
CREATE TABLE lan_identity (
    id INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
    private_key BLOB NOT NULL CHECK (length(private_key) > 0)
) STRICT;

-- +goose Down
-- The supported rollback is restoring the pre-upgrade snapshot. A direct
-- downgrade fails if LAN-only devices exist, because v5 requires a key.
ALTER TABLE devices RENAME TO devices_v6;
CREATE TABLE devices (
    id TEXT PRIMARY KEY NOT NULL,
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    node_key TEXT NOT NULL UNIQUE CHECK (length(node_key) = 72 AND node_key GLOB 'nodekey:*'),
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 64),
    paired_at_ms INTEGER NOT NULL
) STRICT;

INSERT INTO devices (id, profile_id, node_key, name, paired_at_ms)
SELECT id, profile_id, node_key, name, paired_at_ms FROM devices_v6;

DROP TABLE devices_v6;
CREATE INDEX devices_profile ON devices (profile_id);
DROP TABLE lan_identity;
