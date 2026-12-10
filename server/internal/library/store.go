package library

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"strings"

	"golang.org/x/text/unicode/norm"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct{ db *db.DB }

func (s store) configure(ctx context.Context, roots []config.LibraryRoot) ([]root, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	old, err := queryRows(ctx, tx, func(row scanner) (id string, err error) {
		err = row.Scan(&id)
		return id, err
	}, `SELECT id FROM library_roots`)
	if err != nil {
		return nil, err
	}
	active := make([]root, 0, len(roots))
	keep := make(map[string]bool, len(roots))
	for _, cfg := range roots {
		r := root{LibraryRoot: cfg}
		err := tx.QueryRowContext(ctx, `INSERT INTO library_roots (id, path, kind) VALUES (?, ?, ?)
			ON CONFLICT (path, kind) DO UPDATE SET kind = excluded.kind RETURNING id`, rand.Text(), cfg.Path, cfg.Kind).Scan(&r.id)
		if err != nil {
			return nil, err
		}
		keep[r.id] = true
		active = append(active, r)
	}
	removed := false
	for _, id := range old {
		if !keep[id] {
			removed = true
			if _, err := tx.ExecContext(ctx, `DELETE FROM library_roots WHERE id = ?`, id); err != nil {
				return nil, err
			}
		}
	}
	if removed {
		if err := pruneGroups(ctx, tx); err != nil {
			return nil, err
		}
	}
	return active, tx.Commit()
}

func (s store) nextGeneration(ctx context.Context) (generation int64, err error) {
	err = s.db.QueryRowContext(ctx, `UPDATE library_scan_generation SET generation = generation + 1 RETURNING generation`).Scan(&generation)
	return
}

func (s store) rootIdentity(ctx context.Context, id string) (identity string, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT filesystem_identity FROM library_roots WHERE id = ?`, id).Scan(&identity)
	return
}

const fileColumns = `t.root_id, t.relative_path, t.id, t.size_bytes, t.mtime_ns, t.ctime_ns, t.file_identity,
	coalesce(t.album_id, ''), coalesce(a.group_key, ''), coalesce(t.book_id, ''), t.invalid_media`
const fileSource = `library_tracks t LEFT JOIN library_albums a ON t.album_id = a.id`

func (s store) batchFiles(ctx context.Context, rootID string, batch []candidate) (map[string]catalogFile, error) {
	args := make([]any, 0, 2*len(batch)+1)
	for _, entry := range batch {
		identity, _ := changeToken(entry.info)
		args = append(args, entry.path, identity)
	}
	args = append(args, rootID)
	values := strings.Repeat("(?, ?),", len(batch)-1) + "(?, ?)"
	// Drive lookups from the bounded batch through the unique track path index.
	files, err := queryRows(ctx, s.db, readCatalogFile, `WITH candidates(path, identity) AS (VALUES `+values+`)
		SELECT `+fileColumns+` FROM candidates c CROSS JOIN `+fileSource+`
		WHERE t.root_id = ? AND t.relative_path = c.path AND t.file_identity = c.identity`, args...)
	if err != nil {
		return nil, err
	}
	prior := make(map[string]catalogFile, len(files))
	for _, file := range files {
		prior[file.path] = file
	}
	return prior, nil
}

func (s store) visitIdentity(ctx context.Context, identity string, visit func(catalogFile) (bool, error)) error {
	return s.visitFiles(ctx, visit, ` WHERE t.file_identity = ?`, identity)
}

func (s store) visitAlbum(ctx context.Context, albumID, movedTrackID string, visit func(catalogFile) (bool, error)) error {
	return s.visitFiles(ctx, visit, ` WHERE t.album_id = ? AND t.id <> ?`, albumID, movedTrackID)
}

func (s store) visitFiles(ctx context.Context, visit func(catalogFile) (bool, error), where string, args ...any) error {
	rows, err := s.db.QueryContext(ctx, `SELECT `+fileColumns+` FROM `+fileSource+where, args...)
	if err != nil {
		return err
	}
	defer func() { _ = rows.Close() }()
	for rows.Next() {
		file, err := readCatalogFile(rows)
		if err != nil {
			return err
		}
		more, err := visit(file)
		if err != nil || !more {
			return err
		}
	}
	return rows.Err()
}

func (s store) applyBatch(ctx context.Context, r root, generation int64, changes []fileChange) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	// Moved files can establish their collection before other inserts.
	for _, change := range changes {
		if change.move != nil {
			if err := moveFile(ctx, tx, r, change); err != nil {
				return err
			}
		}
	}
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

func moveFile(ctx context.Context, tx *sql.Tx, r root, change fileChange) error {
	old, file := change.move, change.file
	key := file.collection(r).key
	if old.bookID != "" && isSingleBook(old.path) && r.Kind == config.Spoken && isSingleBook(file.path) {
		if _, err := tx.ExecContext(ctx, `UPDATE library_books SET root_id = ?, group_key = ? WHERE id = ?
			AND NOT EXISTS (SELECT 1 FROM library_books WHERE root_id = ? AND group_key = ?)
			AND NOT EXISTS (SELECT 1 FROM library_tracks WHERE book_id = ? AND id <> ?)`,
			r.id, key, old.bookID, r.id, key, old.bookID, old.id); err != nil {
			return err
		}
	}
	if change.moveAlbum {
		if _, err := tx.ExecContext(ctx, `UPDATE library_albums SET group_key = ? WHERE id = ? AND group_key = ?
			AND NOT EXISTS (SELECT 1 FROM library_albums WHERE group_key = ?)`, key, old.albumID, old.albumKey, key); err != nil {
			return err
		}
	}
	_, err := tx.ExecContext(ctx, `UPDATE library_tracks SET root_id = ?, relative_path = ? WHERE id = ?`, r.id, file.path, old.id)
	return err
}

func (s store) finishScan(ctx context.Context, roots []*rootScan, generation int64) (int, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer func() { _ = tx.Rollback() }()
	var removed int
	for _, r := range roots {
		if _, err := tx.ExecContext(ctx, `UPDATE library_roots SET filesystem_identity = ? WHERE id = ?`, r.identity, r.id); err != nil {
			return 0, err
		}
		res, err := tx.ExecContext(ctx, `DELETE FROM library_tracks WHERE root_id = ? AND (scan_generation < ? OR invalid_media = 1)`, r.id, generation)
		if err != nil {
			return 0, err
		}
		count, err := res.RowsAffected()
		if err != nil {
			return 0, err
		}
		removed += int(count)
	}
	if err := pruneGroups(ctx, tx); err != nil {
		return 0, err
	}
	return removed, tx.Commit()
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
		id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns, file_identity, scan_generation,
		title, artist, collection, collection_artist, artist_id, album_artist_id, album_id, book_id,
		disc_number, track_number, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters
	) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
	ON CONFLICT (root_id, relative_path, file_identity) DO UPDATE SET
		size_bytes = excluded.size_bytes, mtime_ns = excluded.mtime_ns, ctime_ns = excluded.ctime_ns,
		scan_generation = excluded.scan_generation, invalid_media = 0, title = excluded.title, artist = excluded.artist,
		collection = excluded.collection, collection_artist = excluded.collection_artist, artist_id = excluded.artist_id,
		album_artist_id = excluded.album_artist_id, album_id = excluded.album_id, book_id = excluded.book_id, disc_number = excluded.disc_number,
		track_number = excluded.track_number, duration_ms = excluded.duration_ms, codec = excluded.codec,
		has_cover = excluded.has_cover, normalized_tags = excluded.normalized_tags, raw_tags = excluded.raw_tags, chapters = excluded.chapters`,
		rand.Text(), r.id, f.path, f.size, f.mtime, f.ctime, f.identity, generation,
		norm.NFC.String(f.title()), optional(norm.NFC.String(f.Tags.Artist)), norm.NFC.String(group.title), optional(norm.NFC.String(group.artist)),
		artistID, albumArtistID, albumID, bookID, optional(f.Tags.Disc), optional(f.Tags.Track), max(0, f.Duration.Milliseconds()), f.Codec,
		f.HasCover, string(tags), string(raw), string(chapters))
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
	(SELECT collection_artist FROM library_tracks WHERE album_id = a.id ORDER BY ` + partOrder + ` LIMIT 1),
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
	count(t.id), sum(t.duration_ms), max(t.has_cover)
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

const trackDetails = `SELECT id, title, artist, disc_number, track_number, duration_ms, codec, has_cover, chapters FROM library_tracks`

func (s store) search(ctx context.Context, query string, p page) ([]apigen.LibrarySearchHit, error) {
	return queryRows(ctx, s.db, func(row scanner) (hit apigen.LibrarySearchHit, err error) {
		err = row.Scan(&hit.Id, &hit.Title, &hit.Artist, &hit.Collection, &hit.AlbumId, &hit.BookId)
		return hit, err
	}, `SELECT t.id, t.title, t.artist, t.collection, t.album_id, t.book_id FROM library_search
		JOIN library_tracks t ON t.row_id = library_search.rowid WHERE library_search MATCH ?
		ORDER BY rank, t.title COLLATE NOCASE, t.id LIMIT ? OFFSET ?`, query, p.limit+1, p.offset)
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
