package library

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"path/filepath"
	"strings"

	"golang.org/x/text/unicode/norm"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct{ db *db.DB }

func (s store) nextGeneration(ctx context.Context) (generation int64, err error) {
	err = s.db.QueryRowContext(ctx, `UPDATE library_scan_generation SET generation = generation + 1 RETURNING generation`).Scan(&generation)
	return
}

func (s store) trackCount(ctx context.Context, rootID string) (count int, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT count(*) FROM library_tracks WHERE root_id = ?`, rootID).Scan(&count)
	return
}

func (s store) batchFiles(ctx context.Context, rootID string, batch []candidate) (map[string]catalogFile, error) {
	args := make([]any, 1, len(batch)+1)
	args[0] = rootID
	for _, entry := range batch {
		args = append(args, entry.path)
	}
	paths := strings.Repeat("?,", len(batch)-1) + "?"
	files, err := queryRows(ctx, s.db, func(row scanner) (f catalogFile, err error) {
		err = row.Scan(&f.path, &f.id, &f.size, &f.mtime, &f.ctime, &f.invalid, &f.identity, &f.reprobe, &f.gainDB)
		return f, err
	}, `SELECT relative_path, id, size_bytes, mtime_ns, ctime_ns, invalid_media, file_identity, needs_reprobe, json_extract(normalized_tags, '$.GainDB') FROM library_tracks
		WHERE root_id = ? AND relative_path IN (`+paths+`)`, args...)
	if err != nil {
		return nil, err
	}
	prior := make(map[string]catalogFile, len(files))
	for _, file := range files {
		prior[file.path] = file
	}
	return prior, nil
}

func (s store) applyBatch(ctx context.Context, r root, generation int64, changes []fileChange) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	for _, change := range changes {
		if change.seenID != "" {
			if _, err := tx.ExecContext(ctx, `UPDATE library_tracks SET scan_generation = ?, invalid_media = ? WHERE id = ?`,
				generation, change.invalid, change.seenID); err != nil {
				return err
			}
		} else if err := putFile(ctx, tx, r, generation, change.file); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func (s store) pruneRoot(ctx context.Context, rootID string, generation int64) (int, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer func() { _ = tx.Rollback() }()
	res, err := tx.ExecContext(ctx, `DELETE FROM library_tracks WHERE root_id = ? AND (scan_generation < ? OR invalid_media = 1)`, rootID, generation)
	if err != nil {
		return 0, err
	}
	count, err := res.RowsAffected()
	if err != nil {
		return 0, err
	}
	if err := pruneGroups(ctx, tx); err != nil {
		return 0, err
	}
	return int(count), tx.Commit()
}

func putFile(ctx context.Context, tx *sql.Tx, r root, generation int64, f indexedFile) error {
	group := f.collection(r)
	var artistID, albumArtistID, albumID, bookID *string
	if r.Kind == config.Spoken {
		if err := tx.QueryRowContext(ctx, `INSERT INTO library_books (id, root_id, group_key) VALUES (?, ?, ?)
			ON CONFLICT (root_id, group_key) DO UPDATE SET group_key = excluded.group_key RETURNING id`,
			rand.Text(), r.id, group.key).Scan(&bookID); err != nil {
			return err
		}
	} else {
		var err error
		artistID, err = putArtist(ctx, tx, f.Tags.Artist)
		if err != nil {
			return err
		}
		albumArtistID, err = putArtist(ctx, tx, group.artist)
		if err != nil {
			return err
		}
		if err := tx.QueryRowContext(ctx, `INSERT INTO library_albums (id, group_key) VALUES (?, ?)
			ON CONFLICT (group_key) DO UPDATE SET group_key = excluded.group_key RETURNING id`,
			rand.Text(), group.key).Scan(&albumID); err != nil {
			return err
		}
	}
	tags, err := json.Marshal(f.Tags)
	if err != nil {
		return err
	}
	raw, err := json.Marshal(f.RawTags)
	if err != nil {
		return err
	}
	chapters, err := json.Marshal(f.Chapters)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO library_tracks (
		id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns, scan_generation,
		title, artist, collection, collection_artist, artist_id, album_artist_id, album_id, book_id,
		disc_number, track_number, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters, container, file_identity, audio_stream
	) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
	ON CONFLICT (root_id, relative_path) DO UPDATE SET
		size_bytes = excluded.size_bytes, mtime_ns = excluded.mtime_ns, ctime_ns = excluded.ctime_ns,
		scan_generation = excluded.scan_generation, invalid_media = 0, needs_reprobe = 0, title = excluded.title, artist = excluded.artist,
		collection = excluded.collection, collection_artist = excluded.collection_artist, artist_id = excluded.artist_id,
		album_artist_id = excluded.album_artist_id, album_id = excluded.album_id, book_id = excluded.book_id, disc_number = excluded.disc_number,
		track_number = excluded.track_number, duration_ms = excluded.duration_ms, codec = excluded.codec,
		has_cover = excluded.has_cover, normalized_tags = excluded.normalized_tags, raw_tags = excluded.raw_tags, chapters = excluded.chapters,
		container = excluded.container, file_identity = excluded.file_identity, audio_stream = excluded.audio_stream`,
		rand.Text(), r.id, f.path, f.size, f.mtime, f.ctime, generation,
		norm.NFC.String(f.title()), optional(norm.NFC.String(f.Tags.Artist)), norm.NFC.String(group.title), optional(norm.NFC.String(group.artist)),
		artistID, albumArtistID, albumID, bookID, optional(f.Tags.Disc), optional(f.Tags.Track), max(0, f.Duration.Milliseconds()), f.Codec,
		f.HasCover, string(tags), string(raw), string(chapters), f.Container, f.identity, f.AudioStream)
	return err
}

func putArtist(ctx context.Context, tx *sql.Tx, name string) (id *string, err error) {
	if name != "" {
		err = tx.QueryRowContext(ctx, `INSERT INTO library_artists (id, name_key, name) VALUES (?, ?, ?)
			ON CONFLICT (name_key) DO UPDATE SET name_key = excluded.name_key RETURNING id`,
			rand.Text(), strings.ToLower(name), name).Scan(&id)
	}
	return id, err
}

type catalogWriter interface {
	ExecContext(context.Context, string, ...any) (sql.Result, error)
}

func pruneGroups(ctx context.Context, tx catalogWriter) error {
	for _, query := range []string{
		`DELETE FROM library_albums WHERE NOT EXISTS (SELECT 1 FROM library_tracks WHERE album_id = library_albums.id)`,
		`DELETE FROM library_books WHERE NOT EXISTS (SELECT 1 FROM library_tracks WHERE book_id = library_books.id)
         AND NOT EXISTS (SELECT 1 FROM library_book_aliases WHERE book_id = library_books.id)`,
		`DELETE FROM library_artists WHERE NOT EXISTS (SELECT 1 FROM library_tracks WHERE artist_id = library_artists.id)
		 AND NOT EXISTS (SELECT 1 FROM library_tracks WHERE album_artist_id = library_artists.id)`,
	} {
		if _, err := tx.ExecContext(ctx, query); err != nil {
			return err
		}
	}
	return nil
}

func (s store) playbackTrack(ctx context.Context, id string) (track playbackTrack, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT r.path, t.relative_path, t.codec, t.container,
		t.size_bytes, t.mtime_ns, t.ctime_ns, t.file_identity, t.audio_stream,
		COALESCE(json_extract(t.raw_tags, '$.major_brand[0]'), '')
		FROM library_tracks t JOIN library_roots r ON r.id = t.root_id
		WHERE t.id = ? AND t.invalid_media = 0`, id).Scan(&track.root, &track.path,
		&track.codec, &track.container, &track.size, &track.mtime, &track.ctime, &track.identity, &track.audioStream, &track.brand)
	if errors.Is(err, sql.ErrNoRows) {
		return playbackTrack{}, ErrPlaybackNotFound
	}
	return track, err
}

func catalogError(err error) error {
	if errors.Is(err, sql.ErrNoRows) {
		return errNotFound
	}
	return err
}

func queryRows[T any](ctx context.Context, q querier, read func(scanner) (T, error), query string, args ...any) ([]T, error) {
	rows, err := q.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	result := make([]T, 0)
	for rows.Next() {
		item, err := read(rows)
		if err != nil {
			return nil, err
		}
		result = append(result, item)
	}
	return result, rows.Err()
}

type querier interface {
	QueryContext(context.Context, string, ...any) (*sql.Rows, error)
}

// items returns summaries of the listed albums, books and tracks that are in
// the catalog, keyed by ID. Tracks include their collection.
func (s store) items(ctx context.Context, albumIDs, bookIDs, trackIDs []string) (Items, error) {
	items := Items{Albums: map[string]apigen.LibraryAlbum{}, Books: map[string]apigen.LibraryBook{}, Tracks: map[string]apigen.LibraryTrack{}}
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return items, err
	}
	defer func() { _ = tx.Rollback() }()
	const ids = ` IN (SELECT value FROM json_each(?))`
	albums, err := queryRows(ctx, tx, readAlbum, albumSummary+` WHERE a.id`+ids+` GROUP BY a.id`, jsonIDs(albumIDs))
	if err != nil {
		return items, err
	}
	books, err := queryRows(ctx, tx, readBook, bookSummary+` WHERE b.id IN (SELECT coalesce(a.book_id, value) FROM json_each(?) LEFT JOIN library_book_aliases a ON a.id = value) GROUP BY b.id`, jsonIDs(bookIDs))
	if err != nil {
		return items, err
	}
	tracks, err := queryRows(ctx, tx, readListedTrack, listedTracks+` WHERE id`+ids, jsonIDs(trackIDs))
	if err != nil {
		return items, err
	}
	for _, a := range albums {
		items.Albums[a.Id] = a
	}
	for _, b := range books {
		items.Books[b.Id] = b
	}
	aliases, err := queryRows(ctx, tx, func(row scanner) (pair [2]string, err error) {
		err = row.Scan(&pair[0], &pair[1])
		return
	}, `SELECT id, book_id FROM library_book_aliases WHERE id`+ids, jsonIDs(bookIDs))
	if err != nil {
		return items, err
	}
	for _, alias := range aliases {
		if book, ok := items.Books[alias[1]]; ok {
			items.Books[alias[0]] = book
		}
	}
	for _, t := range tracks {
		items.Tracks[t.Id] = t
	}
	return items, err
}

func (s store) trackFiles(ctx context.Context) ([]TrackFile, error) {
	return queryRows(ctx, s.db, func(row scanner) (f TrackFile, err error) {
		var root, rel string
		err = row.Scan(&f.ID, &root, &rel, &f.AlbumID, &f.BookID, &f.Size, &f.DurationMS, &f.Title, &f.Artist, &f.Collection)
		f.Path = filepath.Join(root, filepath.FromSlash(rel))
		return f, err
	}, `SELECT t.id, r.path, t.relative_path, coalesce(t.album_id, ''), coalesce(t.book_id, ''),
		t.size_bytes, t.duration_ms, t.title, coalesce(t.artist, ''), t.collection
		FROM library_tracks t JOIN library_roots r ON r.id = t.root_id
		WHERE t.invalid_media = 0 ORDER BY r.path, t.relative_path`)
}

func (s store) trackOrder(ctx context.Context) (albums, books map[string][]string, err error) {
	type entry struct{ id, album, book string }
	rows, err := queryRows(ctx, s.db, func(row scanner) (e entry, err error) {
		err = row.Scan(&e.id, &e.album, &e.book)
		return e, err
	}, `SELECT id, coalesce(album_id, ''), coalesce(book_id, '') FROM library_tracks
		WHERE invalid_media = 0 AND (album_id IS NOT NULL OR book_id IS NOT NULL) ORDER BY `+partOrder)
	albums, books = map[string][]string{}, map[string][]string{}
	for _, e := range rows {
		if e.album != "" {
			albums[e.album] = append(albums[e.album], e.id)
		}
		if e.book != "" {
			books[e.book] = append(books[e.book], e.id)
		}
	}
	return albums, books, err
}

// Prefer the first embedded cover in playback order. If there is none,
// the first track identifies the folder for the collection's sidecar.
func (s store) coverSource(ctx context.Context, kind apigen.GetLibraryCoverParamsKind, id string) (coverSource, error) {
	var source coverSource
	column := ""
	switch kind {
	case apigen.GetLibraryCoverParamsKindAlbum:
		column = "album_id"
	case apigen.GetLibraryCoverParamsKindBook:
		canonical, err := s.db.CanonicalBookID(ctx, id)
		if err != nil {
			return source, err
		}
		id, column = canonical, "book_id"
	case apigen.GetLibraryCoverParamsKindTrack:
		column = "id"
	default:
		return source, errNotFound
	}
	query := `SELECT id, has_cover FROM library_tracks WHERE invalid_media = 0 AND ` + column + ` = ? ORDER BY has_cover DESC, ` + partOrder + ` LIMIT 1`
	err := s.db.QueryRowContext(ctx, query, id).Scan(&source.id, &source.embedded)
	if errors.Is(err, sql.ErrNoRows) {
		return source, errNotFound
	}
	return source, err
}

func (s store) duplicateFiles(ctx context.Context, p page) ([]apigen.DuplicateCandidate, error) {
	return queryRows(ctx, s.db, func(row scanner) (item apigen.DuplicateCandidate, err error) {
		var root, relative string
		err = row.Scan(&item.TrackId, &root, &relative, &item.SizeBytes, &item.DurationMs)
		item.Path = filepath.Join(root, filepath.FromSlash(relative))
		return item, err
	}, `WITH candidates AS (
 SELECT id, root_id, relative_path, size_bytes, duration_ms,
 count(*) OVER (PARTITION BY size_bytes, duration_ms) AS copies
 FROM library_tracks WHERE invalid_media = 0 AND size_bytes > 0
 )
 SELECT t.id, r.path, t.relative_path, t.size_bytes, t.duration_ms
 FROM candidates t JOIN library_roots r ON r.id = t.root_id
 WHERE t.copies > 1 ORDER BY t.size_bytes DESC, t.duration_ms, t.id LIMIT ? OFFSET ?`, p.limit+1, p.offset)
}
