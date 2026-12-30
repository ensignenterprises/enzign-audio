-- +goose Up
-- What someone chose on the setup page, as one JSON object. A table of its own,
-- so that an older server refuses this database instead of ignoring a choice
-- such as turning away-from-home access off.
CREATE TABLE server_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    settings TEXT NOT NULL CHECK (json_valid(settings))
) STRICT;

-- +goose Down
-- Restore the pre-upgrade snapshot to roll back.
DROP TABLE server_settings;
