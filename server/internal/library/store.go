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
		`DELETE FROM library_books WHERE NOT EXISTS (SELECT 1 FROM library_tracks WHERE book_id = library_books.id)`,
		`DELETE FROM library_artists WHERE NOT EXISTS (SELECT 1 FROM library_tracks WHERE artist_id = library_artists.id)
		 AND NOT EXISTS (SELECT 1 FROM library_tracks WHERE album_artist_id = library_artists.id)`,
	} {
		if _, err := tx.ExecContext(ctx, query); err != nil {
			return err
		}
	}
	return nil
}

const albumSummary = `SELECT a.id,
	(SELECT collection FROM library_tracks WHERE album_id = a.id ORDER BY ` + partOrder + ` LIMIT 1) AS title,
	CASE WHEN count(DISTINCT t.album_artist_id) > 1 THEN '` + variousArtists + `'
		ELSE (SELECT collection_artist FROM library_tracks WHERE album_id = a.id AND collection_artist IS NOT NULL
			ORDER BY ` + partOrder + ` LIMIT 1) END,
	count(t.id), max(t.has_cover)
FROM library_albums a JOIN library_tracks t ON t.album_id = a.id`

func (s store) albums(ctx context.Context, p page) ([]apigen.LibraryAlbum, error) {
	return queryRows(ctx, s.db, readAlbum, albumSummary+`
		GROUP BY a.id ORDER BY title COLLATE NOCASE, a.id LIMIT ? OFFSET ?`, p.limit+1, p.offset)
}

func (s store) album(ctx context.Context, id string) (apigen.LibraryAlbumDetail, error) {
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return apigen.LibraryAlbumDetail{}, err
	}
	defer func() { _ = tx.Rollback() }()
	album, err := readAlbum(tx.QueryRowContext(ctx, albumSummary+` WHERE a.id = ? GROUP BY a.id`, id))
	if err != nil {
		return apigen.LibraryAlbumDetail{}, catalogError(err)
	}
	tracks, err := queryRows(ctx, tx, readTrack, trackDetails+` WHERE album_id = ? ORDER BY `+partOrder, id)
	return apigen.LibraryAlbumDetail{Album: album, Tracks: tracks}, err
}

func (s store) artists(ctx context.Context, p page) ([]apigen.LibraryArtist, error) {
	return queryRows(ctx, s.db, func(row scanner) (artist apigen.LibraryArtist, err error) {
		err = row.Scan(&artist.Id, &artist.Name)
		return artist, err
	}, `SELECT id, name FROM library_artists ORDER BY name COLLATE NOCASE, id LIMIT ? OFFSET ?`, p.limit+1, p.offset)
}

const partOrder = `coalesce(disc_number, 1), track_number IS NULL, track_number, relative_path COLLATE NOCASE, id`
const bookSummary = `SELECT b.id,
	(SELECT collection FROM library_tracks WHERE book_id = b.id ORDER BY ` + partOrder + ` LIMIT 1) AS title,
	(SELECT collection_artist FROM library_tracks WHERE book_id = b.id ORDER BY ` + partOrder + ` LIMIT 1),
	count(t.id), sum(t.duration_ms), max(t.has_cover),
	(SELECT raw_tags FROM library_tracks WHERE book_id = b.id ORDER BY ` + partOrder + ` LIMIT 1)
FROM library_books b JOIN library_tracks t ON t.book_id = b.id`

func (s store) books(ctx context.Context, p page) ([]apigen.LibraryBook, error) {
	return queryRows(ctx, s.db, readBook, bookSummary+`
		GROUP BY b.id ORDER BY title COLLATE NOCASE, b.id LIMIT ? OFFSET ?`, p.limit+1, p.offset)
}

func (s store) book(ctx context.Context, id string) (apigen.LibraryBookDetail, error) {
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	defer func() { _ = tx.Rollback() }()
	book, err := readBook(tx.QueryRowContext(ctx, bookSummary+` WHERE b.id = ? GROUP BY b.id`, id))
	if err != nil {
		return apigen.LibraryBookDetail{}, catalogError(err)
	}
	parts, err := queryRows(ctx, tx, readTrack, trackDetails+` WHERE book_id = ? ORDER BY `+partOrder, id)
	return apigen.LibraryBookDetail{Book: book, Parts: parts}, err
}

const trackDetails = `SELECT id, title, artist, disc_number, track_number, duration_ms, codec, has_cover, chapters, json_extract(normalized_tags, '$.GainDB') FROM library_tracks`

func (s store) search(ctx context.Context, query string, p page) ([]apigen.LibrarySearchHit, error) {
	return queryRows(ctx, s.db, func(row scanner) (hit apigen.LibrarySearchHit, err error) {
		err = row.Scan(&hit.Id, &hit.Title, &hit.Artist, &hit.Collection, &hit.AlbumId, &hit.BookId)
		return hit, err
	}, `SELECT t.id, t.title, t.artist, t.collection, t.album_id, t.book_id FROM library_search
		JOIN library_tracks t ON t.row_id = library_search.rowid WHERE library_search MATCH ?
		ORDER BY rank, t.title COLLATE NOCASE, t.id LIMIT ? OFFSET ?`, query, p.limit+1, p.offset)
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

// configure makes the start-up roots managed, drops managed roots that are no
// longer configured and keeps roots added from an app. A start-up root takes
// over an app-added row for the same path; a different kind replaces it, and
// an app-added root inside or around a start-up root is dropped.
// It returns managed roots in configured order, then app-added roots.
func (s store) configure(ctx context.Context, roots []config.LibraryRoot) ([]root, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	existing, err := listRoots(ctx, tx)
	if err != nil {
		return nil, err
	}
	active := make([]root, 0, len(roots)+len(existing))
	keep := make(map[string]bool, len(roots))
	removed := false
	for _, cfg := range roots {
		r := root{LibraryRoot: cfg, managed: true}
		err := tx.QueryRowContext(ctx, `INSERT INTO library_roots (id, path, kind, source) VALUES (?, ?, ?, ?)
			ON CONFLICT (path, kind) DO UPDATE SET source = excluded.source RETURNING id`,
			rand.Text(), cfg.Path, cfg.Kind, sourceConfig).Scan(&r.id)
		if err != nil {
			return nil, err
		}
		keep[r.id] = true
		active = append(active, r)
	}
	for _, old := range existing {
		switch {
		case keep[old.id]:
		case old.managed || overlapsConfigured(roots, old.Path):
			if err := deleteRoot(ctx, tx, old.id); err != nil {
				return nil, err
			}
			removed = true
		default:
			active = append(active, old)
		}
	}
	if removed {
		if err := pruneGroups(ctx, tx); err != nil {
			return nil, err
		}
	}
	return active, tx.Commit()
}

func listRoots(ctx context.Context, tx *sql.Tx) ([]root, error) {
	return queryRows(ctx, tx, func(row scanner) (r root, err error) {
		var source string
		err = row.Scan(&r.id, &r.Path, &r.Kind, &source)
		r.managed = source == sourceConfig
		return r, err
	}, `SELECT id, path, kind, source FROM library_roots ORDER BY rowid`)
}

func deleteRoot(ctx context.Context, tx *sql.Tx, id string) error {
	_, err := tx.ExecContext(ctx, `DELETE FROM library_roots WHERE id = ?`, id)
	return err
}

// addRoot stores an app-added root.
func (s store) addRoot(ctx context.Context, cfg config.LibraryRoot) (root, error) {
	r := root{LibraryRoot: cfg, id: rand.Text()}
	_, err := s.db.ExecContext(ctx, `INSERT INTO library_roots (id, path, kind, source) VALUES (?, ?, ?, ?)`,
		r.id, cfg.Path, cfg.Kind, sourceOwner)
	return r, err
}

// removeRoot deletes an app-added root with its catalog entries.
func (s store) removeRoot(ctx context.Context, id string) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	res, err := tx.ExecContext(ctx, `DELETE FROM library_roots WHERE id = ? AND source = ?`, id, sourceOwner)
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil {
		return err
	} else if n == 0 {
		return errNotFound
	}
	if err := pruneGroups(ctx, tx); err != nil {
		return err
	}
	return tx.Commit()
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
	books, err := queryRows(ctx, tx, readBook, bookSummary+` WHERE b.id`+ids+` GROUP BY b.id`, jsonIDs(bookIDs))
	if err != nil {
		return items, err
	}
	tracks, err := queryRows(ctx, tx, readListedTrack, `SELECT id, title, artist, disc_number, track_number,
		duration_ms, codec, has_cover, chapters, json_extract(normalized_tags, '$.GainDB'), collection, album_id, book_id FROM library_tracks WHERE id`+ids, jsonIDs(trackIDs))
	for _, a := range albums {
		items.Albums[a.Id] = a
	}
	for _, b := range books {
		items.Books[b.Id] = b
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
		column = "book_id"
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

func (s store) music(ctx context.Context, p page, after string) ([]apigen.LibrarySong, error) {
	return queryRows(ctx, s.db, readSong, `SELECT id, title, artist, disc_number, track_number,
        duration_ms, codec, has_cover, chapters, json_extract(normalized_tags, '$.GainDB'), collection, album_id, book_id, root_id, relative_path
        FROM library_tracks WHERE album_id IS NOT NULL AND invalid_media = 0
        AND id > ? ORDER BY id LIMIT ?`, after, p.limit+1)
}
