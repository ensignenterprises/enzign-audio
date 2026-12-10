-- +goose Up
CREATE TABLE library_roots (
    id TEXT PRIMARY KEY NOT NULL,
    path TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('music', 'spoken')),
    filesystem_identity TEXT NOT NULL DEFAULT '',
    UNIQUE (path, kind)
) STRICT;

CREATE TABLE library_scan_generation (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    generation INTEGER NOT NULL
) STRICT;
INSERT INTO library_scan_generation (id, generation) VALUES (1, 0);

CREATE TABLE library_artists (
    id TEXT PRIMARY KEY NOT NULL,
    name_key TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL
) STRICT;

CREATE TABLE library_albums (
    id TEXT PRIMARY KEY NOT NULL,
    group_key TEXT NOT NULL UNIQUE
) STRICT;

CREATE TABLE library_books (
    id TEXT PRIMARY KEY NOT NULL,
    root_id TEXT NOT NULL REFERENCES library_roots (id) ON DELETE CASCADE,
    group_key TEXT NOT NULL,
    UNIQUE (root_id, group_key)
) STRICT;

CREATE TABLE library_tracks (
    row_id INTEGER PRIMARY KEY,
    id TEXT NOT NULL UNIQUE,
    root_id TEXT NOT NULL REFERENCES library_roots (id) ON DELETE CASCADE,
    relative_path TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    mtime_ns INTEGER NOT NULL,
    ctime_ns INTEGER NOT NULL,
    file_identity TEXT NOT NULL,
    scan_generation INTEGER NOT NULL,
    invalid_media INTEGER NOT NULL DEFAULT 0 CHECK (invalid_media IN (0, 1)),
    title TEXT NOT NULL,
    artist TEXT,
    collection TEXT NOT NULL,
    collection_artist TEXT,
    artist_id TEXT REFERENCES library_artists (id),
    album_artist_id TEXT REFERENCES library_artists (id),
    album_id TEXT REFERENCES library_albums (id),
    book_id TEXT REFERENCES library_books (id),
    disc_number INTEGER,
    track_number INTEGER,
    duration_ms INTEGER NOT NULL,
    codec TEXT NOT NULL,
    has_cover INTEGER NOT NULL CHECK (has_cover IN (0, 1)),
    normalized_tags TEXT NOT NULL CHECK (json_valid(normalized_tags)),
    raw_tags TEXT NOT NULL CHECK (json_valid(raw_tags)),
    chapters TEXT NOT NULL CHECK (json_valid(chapters)),
    -- Keep a displaced inode until the scan can locate its new path or prune it.
    UNIQUE (root_id, relative_path, file_identity),
    CHECK ((album_id IS NULL) <> (book_id IS NULL))
) STRICT;

CREATE INDEX library_tracks_identity ON library_tracks (file_identity);
CREATE INDEX library_tracks_generation ON library_tracks (root_id, scan_generation);
CREATE INDEX library_tracks_artist ON library_tracks (artist_id);
CREATE INDEX library_tracks_album_artist ON library_tracks (album_artist_id);
CREATE INDEX library_tracks_album ON library_tracks (album_id);
CREATE INDEX library_tracks_book ON library_tracks (book_id);

CREATE VIRTUAL TABLE library_search USING fts5 (
    title, artist, collection, collection_artist,
    content = 'library_tracks', content_rowid = 'row_id', tokenize = 'unicode61'
);

-- +goose StatementBegin
CREATE TRIGGER library_search_insert AFTER INSERT ON library_tracks BEGIN
    INSERT INTO library_search (rowid, title, artist, collection, collection_artist)
    VALUES (new.row_id, new.title, new.artist, new.collection, new.collection_artist);
END;
-- +goose StatementEnd

-- +goose StatementBegin
CREATE TRIGGER library_search_delete AFTER DELETE ON library_tracks BEGIN
    INSERT INTO library_search (library_search, rowid, title, artist, collection, collection_artist)
    VALUES ('delete', old.row_id, old.title, old.artist, old.collection, old.collection_artist);
END;
-- +goose StatementEnd

-- +goose StatementBegin
CREATE TRIGGER library_search_update AFTER UPDATE OF title, artist, collection, collection_artist ON library_tracks BEGIN
    INSERT INTO library_search (library_search, rowid, title, artist, collection, collection_artist)
    VALUES ('delete', old.row_id, old.title, old.artist, old.collection, old.collection_artist);
    INSERT INTO library_search (rowid, title, artist, collection, collection_artist)
    VALUES (new.row_id, new.title, new.artist, new.collection, new.collection_artist);
END;
-- +goose StatementEnd

-- +goose Down
DROP TRIGGER library_search_update;
DROP TRIGGER library_search_delete;
DROP TRIGGER library_search_insert;
DROP TABLE library_search;
DROP TABLE library_tracks;
DROP TABLE library_books;
DROP TABLE library_albums;
DROP TABLE library_artists;
DROP TABLE library_scan_generation;
DROP TABLE library_roots;
