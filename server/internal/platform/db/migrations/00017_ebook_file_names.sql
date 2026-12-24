-- +goose Up
-- An ebook ID changes whenever its file is copied again. The filename lets a
-- place and its highlights follow the book to the new ID. It is null for a
-- place saved before this migration, until a reader next loads that place.
ALTER TABLE ebook_reading ADD COLUMN filename TEXT;

-- +goose Down
-- Restore the pre-upgrade snapshot to roll back.
ALTER TABLE ebook_reading DROP COLUMN filename;
