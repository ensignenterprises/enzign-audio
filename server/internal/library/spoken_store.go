package library

import (
	"context"
	"database/sql"
	"path"
	"slices"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func (s store) folderAudio(ctx context.Context, p page, after string, spoken bool) ([]apigen.LibrarySong, error) {
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	songs, err := queryRows(ctx, tx, readSong, listedColumns+`, root_id, relative_path
        FROM library_tracks t WHERE (book_id IS NOT NULL) = ? AND invalid_media = 0
        AND id > ? ORDER BY id LIMIT ?`, spoken, after, p.limit+1)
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
	summaries, err := queryRows(ctx, tx, readBook, bookSummary+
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
func orderedSpoken(ctx context.Context, q querier, bookIDs []string) (map[string][]string, error) {
	query := `SELECT id, book_id, relative_path, disc_number, track_number FROM library_tracks
        WHERE book_id IS NOT NULL AND invalid_media = 0`
	var args []any
	if bookIDs != nil {
		query += ` AND book_id IN (SELECT value FROM json_each(?))`
		args = append(args, jsonIDs(bookIDs))
	}
	parts, err := queryRows(ctx, q, func(row scanner) (part spokenPart, err error) {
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
