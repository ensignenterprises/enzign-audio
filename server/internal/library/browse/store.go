package browse

import (
	"context"
	"database/sql"
	"errors"
	"path"
	"slices"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Store reads catalog data for music and spoken audio.
type Store struct{ DB *db.DB }

type catalogError string

func (e catalogError) Error() string { return string(e) }

// ErrNotFound means the requested item has no indexed audio.
const ErrNotFound catalogError = "Library item not found"

func databaseError(err error) error {
	if errors.Is(err, sql.ErrNoRows) {
		return ErrNotFound
	}
	return err
}

// variousArtists is shown for an album whose tracks name different artists.
const variousArtists = "Various Artists"

const albumSummary = `SELECT a.id,
	(SELECT collection FROM library_tracks WHERE album_id = a.id ORDER BY ` + partOrder + ` LIMIT 1) AS title,
	CASE WHEN count(DISTINCT t.album_artist_id) > 1 THEN '` + variousArtists + `'
		ELSE (SELECT collection_artist FROM library_tracks WHERE album_id = a.id AND collection_artist IS NOT NULL
			ORDER BY ` + partOrder + ` LIMIT 1) END,
	count(t.id), max(t.has_cover)
FROM library_albums a JOIN library_tracks t ON t.album_id = a.id`

// Albums lists one title-ordered page.
func (s Store) Albums(ctx context.Context, limit, offset int) ([]apigen.LibraryAlbum, error) {
	return db.QueryRows(ctx, s.DB, readAlbum, albumSummary+`
		GROUP BY a.id ORDER BY title COLLATE NOCASE, a.id LIMIT ? OFFSET ?`, limit+1, offset)
}

// Album loads an album and its tracks.
func (s Store) Album(ctx context.Context, id string) (apigen.LibraryAlbumDetail, error) {
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return apigen.LibraryAlbumDetail{}, err
	}
	defer func() { _ = tx.Rollback() }()
	album, err := readAlbum(tx.QueryRowContext(ctx, albumSummary+` WHERE a.id = ? GROUP BY a.id`, id))
	if err != nil {
		return apigen.LibraryAlbumDetail{}, databaseError(err)
	}
	tracks, err := db.QueryRows(ctx, tx, readListedTrack, listedTracks+` WHERE album_id = ? ORDER BY `+partOrder, id)
	return apigen.LibraryAlbumDetail{Album: album, Tracks: tracks}, err
}

// Artists lists one name-ordered page.
func (s Store) Artists(ctx context.Context, limit, offset int) ([]apigen.LibraryArtist, error) {
	return db.QueryRows(ctx, s.DB, readArtist, `SELECT id, name FROM library_artists ORDER BY name COLLATE NOCASE, id LIMIT ? OFFSET ?`, limit+1, offset)
}

const partOrder = `coalesce(disc_number, 1), track_number IS NULL, track_number, relative_path COLLATE NOCASE, id`
const bookSummary = `SELECT b.id,
	CASE WHEN count(t.id) = 1 AND lower(substr(min(t.relative_path), -4)) = '.m4b' THEN min(t.title)
      ELSE (SELECT collection FROM library_tracks WHERE book_id = b.id ORDER BY ` + partOrder + ` LIMIT 1) END AS title,
	(SELECT collection_artist FROM library_tracks WHERE book_id = b.id ORDER BY ` + partOrder + ` LIMIT 1),
	count(t.id), sum(t.duration_ms), max(t.has_cover),
	(SELECT raw_tags FROM library_tracks WHERE book_id = b.id ORDER BY ` + partOrder + ` LIMIT 1)
FROM library_books b JOIN library_tracks t ON t.book_id = b.id`

// Books lists one title-ordered page.
func (s Store) Books(ctx context.Context, limit, offset int) ([]apigen.LibraryBook, error) {
	return db.QueryRows(ctx, s.DB, readBook, bookSummary+`
		GROUP BY b.id ORDER BY title COLLATE NOCASE, b.id LIMIT ? OFFSET ?`, limit+1, offset)
}

// Book loads a story and its ordered parts.
func (s Store) Book(ctx context.Context, id string) (apigen.LibraryBookDetail, error) {
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	defer func() { _ = tx.Rollback() }()
	book, err := readBook(tx.QueryRowContext(ctx, bookSummary+` WHERE b.id = coalesce((SELECT book_id FROM library_book_aliases WHERE id = ?1), ?1) GROUP BY b.id`, id))
	if err != nil {
		return apigen.LibraryBookDetail{}, databaseError(err)
	}
	parts, err := db.QueryRows(ctx, tx, readListedTrack, listedTracks+` WHERE book_id = ? AND invalid_media = 0`, book.Id)
	if err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	order, err := orderedSpoken(ctx, tx, []string{book.Id})
	if err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	byID := make(map[string]apigen.LibraryTrack, len(parts))
	for _, part := range parts {
		byID[part.Id] = part
	}
	tracks := make([]apigen.LibraryTrack, 0, len(parts))
	for _, id := range order[book.Id] {
		tracks = append(tracks, byID[id])
	}
	previous, err := db.QueryRows(ctx, tx, func(row db.Scanner) (id string, err error) {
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

// Search runs a normalized FTS query.
func (s Store) Search(ctx context.Context, query string, limit, offset int) ([]apigen.LibrarySearchHit, error) {
	return db.QueryRows(ctx, s.DB, func(row db.Scanner) (hit apigen.LibrarySearchHit, err error) {
		err = row.Scan(&hit.Id, &hit.Title, &hit.Artist, &hit.Collection, &hit.AlbumId, &hit.BookId)
		return hit, err
	}, `SELECT t.id, t.title, t.artist, t.collection, t.album_id, t.book_id FROM library_search
		JOIN library_tracks t ON t.row_id = library_search.rowid WHERE library_search MATCH ?
		ORDER BY rank, t.title COLLATE NOCASE, t.id LIMIT ? OFFSET ?`, query, limit+1, offset)
}

// ArtistTracks loads one page of an artist’s matching tracks, plus a paging sentinel.
func (s Store) ArtistTracks(ctx context.Context, id, query string, limit, offset int) (apigen.LibraryArtistTracksPage, error) {
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return apigen.LibraryArtistTracksPage{}, err
	}
	defer func() { _ = tx.Rollback() }()
	artist, err := readArtist(tx.QueryRowContext(ctx, `SELECT id, name FROM library_artists WHERE id = ?`, id))
	if err != nil {
		return apigen.LibraryArtistTracksPage{}, databaseError(err)
	}
	filter := ` WHERE (t.artist_id = ?1 OR t.album_artist_id = ?1) AND t.invalid_media = 0`
	if query != "" {
		filter += ` AND t.row_id IN (SELECT rowid FROM library_search WHERE library_search MATCH ?4)`
	}
	args := []any{id, limit + 1, offset}
	if query != "" {
		args = append(args, query)
	}
	tracks, err := db.QueryRows(ctx, tx, readListedTrack, listedTracks+filter+
		` ORDER BY t.collection COLLATE NOCASE, `+partOrder+` LIMIT ?2 OFFSET ?3`, args...)
	return apigen.LibraryArtistTracksPage{Artist: artist, Items: tracks}, err
}

// Items returns summaries of the listed albums, books and tracks that are in
// the catalog, keyed by ID. Tracks include their collection.
func (s Store) Items(ctx context.Context, albumIDs, bookIDs, trackIDs []string) (Items, error) {
	items := Items{Albums: map[string]apigen.LibraryAlbum{}, Books: map[string]apigen.LibraryBook{}, Tracks: map[string]apigen.LibraryTrack{}}
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return items, err
	}
	defer func() { _ = tx.Rollback() }()
	const ids = ` IN (SELECT value FROM json_each(?))`
	albums, err := db.QueryRows(ctx, tx, readAlbum, albumSummary+` WHERE a.id`+ids+` GROUP BY a.id`, jsonIDs(albumIDs))
	if err != nil {
		return items, err
	}
	books, err := db.QueryRows(ctx, tx, readBook, bookSummary+` WHERE b.id IN (SELECT coalesce(a.book_id, value) FROM json_each(?) LEFT JOIN library_book_aliases a ON a.id = value) GROUP BY b.id`, jsonIDs(bookIDs))
	if err != nil {
		return items, err
	}
	tracks, err := db.QueryRows(ctx, tx, readListedTrack, listedTracks+` WHERE id`+ids, jsonIDs(trackIDs))
	if err != nil {
		return items, err
	}
	for _, a := range albums {
		items.Albums[a.Id] = a
	}
	for _, b := range books {
		items.Books[b.Id] = b
	}
	aliases, err := db.QueryRows(ctx, tx, func(row db.Scanner) (pair [2]string, err error) {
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

// FolderAudio lists indexed audio and its relative folder components.
func (s Store) FolderAudio(ctx context.Context, limit int, after string, spoken bool) ([]apigen.LibrarySong, error) {
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	songs, err := db.QueryRows(ctx, tx, readSong, listedColumns+`, root_id, relative_path
        FROM library_tracks t WHERE (book_id IS NOT NULL) = ? AND invalid_media = 0
        AND id > ? ORDER BY id LIMIT ?`, spoken, after, limit+1)
	if err != nil || !spoken || len(songs) == 0 {
		return songs, err
	}

	books := make(map[string]apigen.LibraryBook)
	ids := []string{}
	for _, song := range songs {
		id := *song.Track.BookId
		if _, exists := books[id]; !exists {
			books[id] = apigen.LibraryBook{}
			ids = append(ids, id)
		}
	}
	summaries, err := db.QueryRows(ctx, tx, readBook, bookSummary+
		` WHERE b.id IN (SELECT value FROM json_each(?)) GROUP BY b.id`, jsonIDs(ids))
	if err != nil {
		return nil, err
	}
	for _, book := range summaries {
		books[book.Id] = book
	}
	order, err := orderedSpoken(ctx, tx, ids)
	if err != nil {
		return nil, err
	}
	partIndices := make(map[string]int, len(songs))
	for _, tracks := range order {
		for index, id := range tracks {
			partIndices[id] = index
		}
	}
	for i := range songs {
		book := books[*songs[i].Track.BookId]
		songs[i].Track.Collection = &book.Title
		if book.Author != nil {
			songs[i].Track.Artist = book.Author
		}
		songs[i].PartIndex = new(partIndices[songs[i].Track.Id])
	}
	return songs, nil
}

// Only return an ordinal to paired clients. The filename stays on the server.
func orderedSpoken(ctx context.Context, q db.Querier, bookIDs []string) (map[string][]string, error) {
	query := `SELECT id, book_id, relative_path, disc_number, track_number FROM library_tracks
        WHERE book_id IS NOT NULL AND invalid_media = 0`
	var args []any
	if bookIDs != nil {
		query += ` AND book_id IN (SELECT value FROM json_each(?))`
		args = append(args, jsonIDs(bookIDs))
	}
	parts, err := db.QueryRows(ctx, q, func(row db.Scanner) (part spokenPart, err error) {
		var rel string
		err = row.Scan(&part.id, &part.book, &rel, &part.disc, &part.track)
		part.fileOrder = naturalFileOrder(path.Base(rel))
		return
	}, query, args...)
	if err != nil {
		return nil, err
	}
	slices.SortFunc(parts, compareSpokenParts)
	order := make(map[string][]string)
	for _, part := range parts {
		order[part.book] = append(order[part.book], part.id)
	}
	return order, nil
}

// TrackOrder returns the playback order for each collection.
func (s Store) TrackOrder(ctx context.Context) (albums, books map[string][]string, err error) {
	type entry struct{ id, album string }
	rows, err := db.QueryRows(ctx, s.DB, func(row db.Scanner) (e entry, err error) {
		err = row.Scan(&e.id, &e.album)
		return e, err
	}, `SELECT id, album_id FROM library_tracks WHERE invalid_media = 0 AND album_id IS NOT NULL ORDER BY `+partOrder)
	if err != nil {
		return nil, nil, err
	}
	albums = map[string][]string{}
	for _, e := range rows {
		albums[e.album] = append(albums[e.album], e.id)
	}
	books, err = orderedSpoken(ctx, s.DB, nil)
	return albums, books, err
}

// CoverSource prefers a track with an embedded cover. If there is none,
// the first track identifies the folder for the collection's sidecar.
func (s Store) CoverSource(ctx context.Context, kind apigen.GetLibraryCoverParamsKind, id string) (track string, embedded bool, err error) {
	column := ""
	switch kind {
	case apigen.GetLibraryCoverParamsKindAlbum:
		column = "album_id"
	case apigen.GetLibraryCoverParamsKindBook:
		canonical, err := s.DB.CanonicalBookID(ctx, id)
		if err != nil {
			return track, embedded, err
		}
		id, column = canonical, "book_id"
	case apigen.GetLibraryCoverParamsKindTrack:
		column = "id"
	default:
		return "", false, ErrNotFound
	}
	query := `SELECT id, has_cover FROM library_tracks WHERE invalid_media = 0 AND ` + column + ` = ? ORDER BY has_cover DESC, ` + partOrder + ` LIMIT 1`
	err = s.DB.QueryRowContext(ctx, query, id).Scan(&track, &embedded)
	if errors.Is(err, sql.ErrNoRows) {
		return "", false, ErrNotFound
	}
	return track, embedded, err
}
