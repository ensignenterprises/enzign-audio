-- +goose Up
-- Library folders come from start-up settings ('config', re-synced at every
-- start) or are added from an app ('owner', kept until removed). Every
-- existing row came from start-up settings (ADR 0013).
ALTER TABLE library_roots ADD COLUMN source TEXT NOT NULL DEFAULT 'config' CHECK (source IN ('config', 'owner'));

-- +goose Down
-- The supported rollback is restoring the pre-upgrade snapshot.
ALTER TABLE library_roots DROP COLUMN source;
