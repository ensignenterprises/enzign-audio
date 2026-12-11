-- +goose Up
-- Only internal/remote writes these tables.

-- Apps paired with a profile. A device acts for its profile; deleting the
-- profile removes its devices.
CREATE TABLE devices (
    id TEXT PRIMARY KEY NOT NULL,
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    -- The app's tailcat node public key as text (nodekey:<64 hex digits>).
    -- One device per key.
    node_key TEXT NOT NULL UNIQUE CHECK (length(node_key) = 72 AND node_key GLOB 'nodekey:*'),
    -- Validated by the service (1 to 64 characters, no control characters).
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 64),
    paired_at_ms INTEGER NOT NULL
) STRICT;

CREATE INDEX devices_profile ON devices (profile_id);

-- The server's long-lived tailcat identity, so its address survives restarts.
CREATE TABLE remote_identity (
    id INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
    -- Text form: privkey:<64 hex digits>.
    node_private TEXT NOT NULL CHECK (length(node_private) = 72 AND node_private GLOB 'privkey:*'),
    preshared_key BLOB NOT NULL CHECK (length(preshared_key) = 32),
    -- The public relay region picked at first start, as tailcfg.DERPRegion
    -- JSON. Reusing it keeps the address apps saved byte-for-byte the same,
    -- because tailcat addresses embed the region's nodes but not its ID.
    -- NULL until then, or with a custom relay.
    derp_region TEXT CHECK (json_valid(derp_region)),
    created_at_ms INTEGER NOT NULL
) STRICT;

-- +goose Down
DROP TABLE remote_identity;
DROP TABLE devices;
