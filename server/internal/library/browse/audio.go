package browse

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// AudioPage limits one page of FolderAudio to a number of items and, unless
// Bytes is zero, to about that much JSON. A page has at least one item, so that
// paging always goes on.
type AudioPage struct{ Items, Bytes int }

// read stops at the first song that doesn't fit, because long chapter lists
// are slow to read and the next page would read them again.
func (p AudioPage) read(ctx context.Context, q db.Querier, query string, args ...any) (songs []apigen.LibrarySong, more bool, err error) {
	rows, err := q.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, false, err
	}
	defer func() { _ = rows.Close() }()
	songs = []apigen.LibrarySong{}
	size := 0
	for rows.Next() {
		song, err := readSong(rows)
		if err != nil {
			return nil, false, err
		}
		size += jsonSize(song)
		if len(songs) == p.Items || p.Bytes > 0 && size > p.Bytes && len(songs) > 0 {
			return songs, true, nil
		}
		songs = append(songs, song)
	}
	return songs, false, rows.Err()
}

// jsonSize estimates a song's share of an answer from the parts that can be long.
func jsonSize(song apigen.LibrarySong) int {
	size := 400 + len(song.Track.Title)
	for _, folder := range song.Folders {
		size += 3 + len(folder)
	}
	for _, chapter := range song.Track.Chapters {
		size += 60 + len(chapter.Title)
	}
	return size
}
