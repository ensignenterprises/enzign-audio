-- +goose Up
-- Only internal/profiles writes this table. It validates display names
-- (including UTF-8) and derives name_key, which these constraints cannot check.
CREATE TABLE profiles (
    id TEXT PRIMARY KEY NOT NULL,
    -- Unicode White_Space, matching Go's strings.TrimSpace.
    display_name TEXT NOT NULL CHECK (
        length(display_name) BETWEEN 1 AND 64 AND instr(display_name, char(0)) = 0 AND
        display_name = trim(display_name, char(
            9, 10, 11, 12, 13, 32, 133, 160, 5760,
            8192, 8193, 8194, 8195, 8196, 8197, 8198, 8199, 8200, 8201, 8202,
            8232, 8233, 8239, 8287, 12288
        ))
    ),
    -- The store writes the Unicode case-folded key alongside the display name.
    name_key TEXT NOT NULL UNIQUE,
    role TEXT NOT NULL CHECK (role IN ('admin', 'member')),
    created_at_ms INTEGER NOT NULL,
    updated_at_ms INTEGER NOT NULL
) STRICT;

-- +goose Down
DROP TABLE profiles;
