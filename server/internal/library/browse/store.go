package browse

import (
	"context"
	"database/sql"
	"errors"
	"maps"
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
const trackColumns = `SELECT t.id, t.title, coalesce(t.artist, CASE WHEN t.album_id IS NOT NULL THEN t.collection_artist END),
    t.disc_number, t.track_number, t.duration_ms, t.codec, t.has_cover, t.chapters,
    CASE WHEN t.album_id IS NOT NULL THEN json_extract(t.normalized_tags, '$.GainDB') END`

const listedColumns = trackColumns + `,
    t.collection, t.album_id, t.book_id, coalesce(t.artist_id, t.album_artist_id)`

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
	books, err := readBooksByID(ctx, tx, bookIDs)
	if err != nil {
		return items, err
	}
	if err := linkStoryFolders(ctx, tx, books); err != nil {
		return items, err
	}
	tracks, err := db.QueryRows(ctx, tx, readListedTrack, listedTracks+` WHERE id`+ids, jsonIDs(trackIDs))
	if err != nil {
		return items, err
	}
	for _, a := range albums {
		items.Albums[a.Id] = a
	}
	for id, b := range books {
		items.Books[id] = b.book
	}
	for _, t := range tracks {
		items.Tracks[t.Id] = t
	}
	return items, err
}

// FolderAudio lists indexed audio after an ID, with its relative folder
// components, and reports whether more follows.
func (s Store) FolderAudio(ctx context.Context, page AudioPage, after string, spoken bool) (songs []apigen.LibrarySong, more bool, err error) {
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return nil, false, err
	}
	defer func() { _ = tx.Rollback() }()
	songs, more, err = page.read(ctx, tx, listedColumns+`, root_id, relative_path
        FROM library_tracks t WHERE (book_id IS NOT NULL) = ? AND invalid_media = 0
        AND id > ? ORDER BY id LIMIT ?`, spoken, after, page.Items+1)
	if err != nil || !spoken || len(songs) == 0 {
		return songs, more, err
	}
	songs, err = annotateSpokenSongs(ctx, tx, songs)
	return songs, more, err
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
		column = "book_id"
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

// The path range covers the folder prefix using the root/path index.
// The slash check excludes deeper descendants.
const booksInFolder = ` AND t.root_id = ?1 AND t.relative_path >= ?2 || '/'
	AND t.relative_path < ?2 || '0' AND instr(substr(t.relative_path, length(?2) + 2), '/') = 0`

func readFolderBooks(ctx context.Context, q db.Querier, loc storyLocation) (map[string]*indexedBook, error) {
	if loc.folder == "." {
		return readBooks(ctx, q, ` AND t.root_id = ? AND instr(t.relative_path, '/') = 0`, loc.rootID)
	}
	return readBooks(ctx, q, booksInFolder, loc.rootID, loc.folder)
}

// readBooks uses the same first file for display metadata as playback.
func readBooks(ctx context.Context, q db.Querier, filter string, args ...any) (map[string]*indexedBook, error) {
	rows, err := q.QueryContext(ctx, `SELECT t.book_id, t.id, t.root_id, t.relative_path, t.disc_number, t.track_number,
	    t.title, t.collection, t.collection_artist, t.duration_ms, t.has_cover, t.invalid_media
	    FROM library_tracks t WHERE t.book_id IS NOT NULL`+filter, args...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	books := make(map[string]*indexedBook)
	for rows.Next() {
		if err := scanBookPart(rows, books); err != nil {
			return nil, err
		}
	}
	return books, rows.Err()
}

func readBooksByID(ctx context.Context, q db.Querier, ids []string) (map[string]*indexedBook, error) {
	books, err := readBooks(ctx, q, ` AND t.book_id IN (SELECT value FROM json_each(?))`, jsonIDs(ids))
	if err != nil {
		return nil, err
	}
	return books, addBookCredits(ctx, q, slices.Collect(maps.Values(books)))
}

func linkStoryFolders(ctx context.Context, tx *sql.Tx, books map[string]*indexedBook) error {
	counts := make(map[storyLocation]int)
	for _, b := range books {
		loc := b.location
		if loc.folder == "." || !b.playable {
			continue
		}
		count, ok := counts[loc]
		if !ok {
			err := tx.QueryRowContext(ctx, `SELECT count(DISTINCT t.book_id) FROM library_tracks t
			    WHERE t.book_id IS NOT NULL AND t.invalid_media = 0`+booksInFolder, loc.rootID, loc.folder).Scan(&count)
			if err != nil {
				return err
			}
			counts[loc] = count
		}
		if count > 1 {
			b.book.Folder = loc.reference()
		}
	}
	return nil
}

// Decode raw credits only for the summaries being returned, from the chosen first files.
func addBookCredits(ctx context.Context, q db.Querier, books []*indexedBook) error {
	if len(books) == 0 {
		return nil
	}
	byTrack, ids := booksByFirstTrack(books)
	_, err := db.QueryRows(ctx, q, func(row db.Scanner) (struct{}, error) {
		var id, raw string
		err := row.Scan(&id, &raw)
		if err == nil {
			spokenCredits(&byTrack[id].book, raw)
		}
		return struct{}{}, err
	}, `SELECT id, raw_tags FROM library_tracks WHERE id IN (SELECT value FROM json_each(?))`, jsonIDs(ids))
	return err
}

// Books lists one title-ordered page.
func (s Store) Books(ctx context.Context, limit, offset int) ([]apigen.LibraryBook, error) {
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	books, err := readBooks(ctx, tx, "")
	if err != nil {
		return nil, err
	}
	page := bookPage(books, limit, offset)
	if err := addBookCredits(ctx, tx, page); err != nil {
		return nil, err
	}
	items := make([]apigen.LibraryBook, 0, len(page))
	for _, b := range page {
		items = append(items, b.book)
	}
	return items, nil
}

// Book loads a story and its ordered playable files.
func (s Store) Book(ctx context.Context, id string) (apigen.LibraryBookDetail, error) {
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	defer func() { _ = tx.Rollback() }()
	books, err := readBooks(ctx, tx, ` AND t.book_id = ?`, id)
	if err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	book := books[id]
	if book == nil {
		return apigen.LibraryBookDetail{}, ErrNotFound
	}
	if err := linkStoryFolders(ctx, tx, books); err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	if err := addBookCredits(ctx, tx, []*indexedBook{book}); err != nil {
		return apigen.LibraryBookDetail{}, err
	}
	parts, err := bookParts(ctx, tx, []string{id})
	tracks := parts[id]
	if tracks == nil {
		tracks = []apigen.LibraryTrack{}
	}
	return apigen.LibraryBookDetail{Book: book.book, Parts: tracks}, err
}

// StoryFolder lists the books directly in an indexed folder beneath a spoken root.
func (s Store) StoryFolder(ctx context.Context, rootID, folder string) (apigen.LibraryStoryFolderDetail, error) {
	if !validStoryFolder(folder) {
		return apigen.LibraryStoryFolderDetail{}, ErrNotFound
	}
	tx, err := s.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return apigen.LibraryStoryFolderDetail{}, err
	}
	defer func() { _ = tx.Rollback() }()
	loc := storyLocation{rootID, folder}
	books, err := readFolderBooks(ctx, tx, loc)
	if err != nil {
		return apigen.LibraryStoryFolderDetail{}, err
	}
	ordered := orderedFolderBooks(books)
	if len(ordered) < 2 {
		return apigen.LibraryStoryFolderDetail{}, ErrNotFound
	}
	ids := make([]string, 0, len(ordered))
	for _, b := range ordered {
		ids = append(ids, b.book.Id)
	}
	parts, err := bookParts(ctx, tx, ids)
	if err != nil {
		return apigen.LibraryStoryFolderDetail{}, err
	}
	if err := addBookCredits(ctx, tx, ordered); err != nil {
		return apigen.LibraryStoryFolderDetail{}, err
	}
	return storyFolderDetail(loc, ordered, parts), nil
}

func bookParts(ctx context.Context, tx *sql.Tx, ids []string) (map[string][]apigen.LibraryTrack, error) {
	tracks, err := db.QueryRows(ctx, tx, readListedTrack, listedTracks+
		` WHERE invalid_media = 0 AND book_id IN (SELECT value FROM json_each(?))`, jsonIDs(ids))
	if err != nil {
		return nil, err
	}
	order, err := orderedSpoken(ctx, tx, ids)
	if err != nil {
		return nil, err
	}
	return tracksByBook(tracks, order), nil
}

// Only return an ordinal to paired clients. The filename stays on the server.
func orderedSpoken(ctx context.Context, q db.Querier, bookIDs []string) (map[string][]string, error) {
	query := `SELECT id, book_id, relative_path, disc_number, track_number, title, collection FROM library_tracks
        WHERE book_id IS NOT NULL AND invalid_media = 0`
	var args []any
	if bookIDs != nil {
		query += ` AND book_id IN (SELECT value FROM json_each(?))`
		args = append(args, jsonIDs(bookIDs))
	}
	parts, err := db.QueryRows(ctx, q, readSpokenPart, query, args...)
	if err != nil {
		return nil, err
	}
	return orderSpokenParts(parts), nil
}
