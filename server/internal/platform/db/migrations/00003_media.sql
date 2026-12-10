-- +goose Up
-- A regular scan refreshes pre-upgrade rows before playback can use them.
ALTER TABLE library_tracks ADD COLUMN container TEXT NOT NULL DEFAULT '';
ALTER TABLE library_tracks ADD COLUMN file_identity TEXT NOT NULL DEFAULT '';

ALTER TABLE library_tracks ADD COLUMN audio_stream INTEGER NOT NULL DEFAULT 0;

-- +goose Down
ALTER TABLE library_tracks DROP COLUMN audio_stream;
ALTER TABLE library_tracks DROP COLUMN file_identity;
ALTER TABLE library_tracks DROP COLUMN container;
