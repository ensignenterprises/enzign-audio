-- +goose Up
CREATE TABLE profiles (
    id TEXT PRIMARY KEY NOT NULL,
    display_name TEXT NOT NULL CHECK (length(display_name) BETWEEN 1 AND 100),
    role TEXT NOT NULL CHECK (role IN ('admin', 'member'))
) STRICT;

CREATE TABLE devices (
    id TEXT PRIMARY KEY NOT NULL,
    profile_id TEXT NOT NULL REFERENCES profiles (id) ON DELETE CASCADE,
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    token_hash BLOB NOT NULL CHECK (length(token_hash) = 32),
    last_seen_at INTEGER,
    revoked_at INTEGER
) STRICT;

CREATE INDEX devices_profile ON devices (profile_id);

-- +goose StatementBegin
CREATE TRIGGER profiles_keep_admin_on_delete BEFORE DELETE ON profiles
WHEN old.role = 'admin' AND NOT EXISTS (
    SELECT 1 FROM profiles p JOIN devices d ON d.profile_id = p.id
    WHERE p.role = 'admin' AND p.id <> old.id AND d.revoked_at IS NULL
)
BEGIN
    SELECT RAISE(ABORT, 'last household administrator');
END;
-- +goose StatementEnd

-- +goose StatementBegin
CREATE TRIGGER profiles_keep_admin_on_update BEFORE UPDATE OF role ON profiles
WHEN old.role = 'admin' AND new.role <> 'admin' AND NOT EXISTS (
    SELECT 1 FROM profiles p JOIN devices d ON d.profile_id = p.id
    WHERE p.role = 'admin' AND p.id <> old.id AND d.revoked_at IS NULL
)
BEGIN
    SELECT RAISE(ABORT, 'last household administrator');
END;
-- +goose StatementEnd

-- +goose StatementBegin
CREATE TRIGGER devices_keep_admin_on_revoke BEFORE UPDATE OF revoked_at ON devices
WHEN old.revoked_at IS NULL AND new.revoked_at IS NOT NULL
    AND EXISTS (SELECT 1 FROM profiles WHERE id = old.profile_id AND role = 'admin')
    AND NOT EXISTS (
        SELECT 1 FROM profiles p JOIN devices d ON d.profile_id = p.id
        WHERE p.role = 'admin' AND d.id <> old.id AND d.revoked_at IS NULL
    )
BEGIN
    SELECT RAISE(ABORT, 'last household administrator');
END;
-- +goose StatementEnd

-- +goose Down
DROP TRIGGER devices_keep_admin_on_revoke;
DROP TRIGGER profiles_keep_admin_on_update;
DROP TRIGGER profiles_keep_admin_on_delete;
DROP TABLE devices;
DROP TABLE profiles;
