-- +goose Up
-- A device paired over tailcat waits for an admin's approval (ADR 0015).
-- NULL means pending. Devices paired before approval existed stay approved.
ALTER TABLE devices ADD COLUMN approved_at_ms INTEGER;
UPDATE devices SET approved_at_ms = paired_at_ms;

-- +goose Down
-- The supported rollback is restoring the pre-upgrade snapshot. A direct
-- downgrade removes pending devices, because older versions admit every row.
DELETE FROM devices WHERE approved_at_ms IS NULL;
ALTER TABLE devices DROP COLUMN approved_at_ms;
