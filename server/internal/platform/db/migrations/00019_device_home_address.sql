-- +goose Up
-- The server address that a phone paired only for home use knows. Null for
-- other devices and until the server next starts; empty once someone said that
-- the phone was seen to after the server moved.
ALTER TABLE devices ADD COLUMN home_address TEXT;

-- +goose Down
-- Restore the pre-upgrade snapshot to roll back.
ALTER TABLE devices DROP COLUMN home_address;
