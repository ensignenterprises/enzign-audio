package library

import (
	"context"
	"database/sql"
	"slices"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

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
	tracks, err := queryRows(ctx, tx, readListedTrack, listedTracks+` WHERE album_id = ? ORDER BY `+partOrder, id)
	return apigen.LibraryAlbumDetail{Album: album, Tracks: tracks}, err
}

func (s store) artists(ctx context.Context, p page) ([]apigen.LibraryArtist, error) {
	return queryRows(ctx, s.db, readArtist, `SELECT id, name FROM library_artists ORDER BY name COLLATE NOCASE, id LIMIT ? OFFSET ?`, p.limit+1, p.offset)
}

const partOrder = `coalesce(disc_number, 1), track_number IS NULL, track_number, relative_path COLLATE NOCASE, id`
const bookSummary = `SELECT b.id,
	CASE WHEN count(t.id) = 1 AND lower(substr(min(t.relative_path), -4)) = '.m4b' THEN min(t.title)
      ELSE (SELECT collection FROM library_tracks WHERE book_id = b.id ORDER BY ` + partOrder + ` LIMIT 1) END AS title,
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
	book, err := readBook(tx.QueryRowContext(ctx, bookSummary+` WHERE b.id = coalesce((SELECT book_id FROM library_book_aliases WHERE id = ?1), ?1) GROUP BY b.id`, id))
	if err != nil {
		return apigen.LibraryBookDetail{}, catalogError(err)
	}
	parts, err := queryRows(ctx, tx, readSong, listedColumns+`, root_id, relative_path FROM library_tracks t
        WHERE book_id = ? AND invalid_media = 0 ORDER BY `+partOrder, book.Id)
	if err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	slices.SortStableFunc(parts, compareSpokenParts)
	tracks := make([]apigen.LibraryTrack, 0, len(parts))
	for _, part := range parts {
		tracks = append(tracks, part.Track)
	}
	previous, err := queryRows(ctx, tx, func(row scanner) (id string, err error) {
		err = row.Scan(&id)
		return
	}, `SELECT id FROM library_book_aliases WHERE book_id = ? ORDER BY id`, book.Id)
	detail := apigen.LibraryBookDetail{Book: book, Parts: tracks}
	if len(previous) > 0 {
		detail.PreviousIds = &previous
	}
	return detail, err
}

const trackColumns = `SELECT t.id, t.title, coalesce(t.artist, CASE WHEN t.album_id IS NOT NULL THEN t.collection_artist END),
    t.disc_number, t.track_number, t.duration_ms, t.codec, t.has_cover, t.chapters,
    json_extract(t.normalized_tags, '$.GainDB')`

const listedColumns = trackColumns + `,
    CASE WHEN t.book_id IS NOT NULL AND lower(substr(t.relative_path, -4)) = '.m4b'
        AND NOT EXISTS (SELECT 1 FROM library_tracks p WHERE p.book_id = t.book_id AND p.id <> t.id)
        THEN t.title ELSE t.collection END,
    t.album_id, t.book_id, coalesce(t.artist_id, t.album_artist_id)`

const listedTracks = listedColumns + ` FROM library_tracks t`

func (s store) search(ctx context.Context, query string, p page) ([]apigen.LibrarySearchHit, error) {
	return queryRows(ctx, s.db, func(row scanner) (hit apigen.LibrarySearchHit, err error) {
		err = row.Scan(&hit.Id, &hit.Title, &hit.Artist, &hit.Collection, &hit.AlbumId, &hit.BookId)
		return hit, err
	}, `SELECT t.id, t.title, t.artist, t.collection, t.album_id, t.book_id FROM library_search
		JOIN library_tracks t ON t.row_id = library_search.rowid WHERE library_search MATCH ?
		ORDER BY rank, t.title COLLATE NOCASE, t.id LIMIT ? OFFSET ?`, query, p.limit+1, p.offset)
}

func (s store) folderAudio(ctx context.Context, p page, after string, spoken bool) ([]apigen.LibrarySong, error) {
	return queryRows(ctx, s.db, readSong, listedColumns+`, root_id, relative_path
        FROM library_tracks t WHERE (book_id IS NOT NULL) = ? AND invalid_media = 0
        AND id > ? ORDER BY id LIMIT ?`, spoken, after, p.limit+1)
}

func (s store) artistTracks(ctx context.Context, id, query string, p page) (apigen.LibraryArtistTracksPage, error) {
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return apigen.LibraryArtistTracksPage{}, err
	}
	defer func() { _ = tx.Rollback() }()
	artist, err := readArtist(tx.QueryRowContext(ctx, `SELECT id, name FROM library_artists WHERE id = ?`, id))
	if err != nil {
		return apigen.LibraryArtistTracksPage{}, catalogError(err)
	}
	filter := ` WHERE (t.artist_id = ?1 OR t.album_artist_id = ?1) AND t.invalid_media = 0`
	if query != "" {
		filter += ` AND t.row_id IN (SELECT rowid FROM library_search WHERE library_search MATCH ?4)`
	}
	args := []any{id, p.limit + 1, p.offset}
	if query != "" {
		args = append(args, query)
	}
	tracks, err := queryRows(ctx, tx, readListedTrack, listedTracks+filter+
		` ORDER BY t.collection COLLATE NOCASE, `+partOrder+` LIMIT ?2 OFFSET ?3`, args...)
	items, next := pageItems(p, tracks)
	return apigen.LibraryArtistTracksPage{Artist: artist, Items: items, NextOffset: next}, err
}
