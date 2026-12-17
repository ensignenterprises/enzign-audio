// Package browse reads indexed audio and builds the library catalog responses.
package browse

import (
	"cmp"
	"encoding/json"
	"path"
	"slices"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// Items holds summaries of library items, keyed by ID. IDs that are not in
// the catalog are absent. Track media URLs are left empty for the caller.
type Items struct {
	Albums map[string]apigen.LibraryAlbum
	Books  map[string]apigen.LibraryBook
	Tracks map[string]apigen.LibraryTrack
}

func readAlbum(row db.Scanner) (album apigen.LibraryAlbum, err error) {
	err = row.Scan(&album.Id, &album.Title, &album.Artist, &album.TrackCount, &album.HasCover)
	return album, err
}

func readArtist(row db.Scanner) (artist apigen.LibraryArtist, err error) {
	err = row.Scan(&artist.Id, &artist.Name)
	return artist, err
}

func jsonIDs(ids []string) string {
	if ids == nil {
		ids = []string{}
	}
	data, _ := json.Marshal(ids) // a []string always marshals
	return string(data)
}

func readListedTrack(row db.Scanner) (apigen.LibraryTrack, error) {
	return readTrackColumns(row)
}

func readTrackColumns(row db.Scanner, extra ...any) (track apigen.LibraryTrack, err error) {
	var data, collection string
	columns := []any{&track.Id, &track.Title, &track.Artist, &track.DiscNumber, &track.TrackNumber,
		&track.DurationMs, &track.Codec, &track.HasCover, &data, &track.GainDb, &collection, &track.AlbumId, &track.BookId, &track.ArtistId}
	if err := row.Scan(append(columns, extra...)...); err != nil {
		return track, err
	}
	var chapters []probe.Chapter
	if err := json.Unmarshal([]byte(data), &chapters); err != nil {
		return track, err
	}
	track.Chapters = publicChapters(chapters)
	track.Collection = &collection
	return track, nil
}

func readSong(row db.Scanner) (song apigen.LibrarySong, err error) {
	var relative string
	song.Track, err = readTrackColumns(row, &song.RootId, &relative)
	song.Folders = musicFolders(relative)
	return song, err
}

func musicFolders(relative string) []string {
	parts := strings.Split(relative, "/")
	return parts[:len(parts)-1]
}
func publicChapters(chapters []probe.Chapter) []apigen.LibraryChapter {
	result := make([]apigen.LibraryChapter, 0, len(chapters))
	for _, chapter := range chapters {
		start := max(0, chapter.Start.Milliseconds())
		result = append(result, apigen.LibraryChapter{
			Title: chapter.Title, StartMs: start, EndMs: max(start, chapter.End.Milliseconds()),
		})
	}
	slices.SortStableFunc(result, func(a, b apigen.LibraryChapter) int { return cmp.Compare(a.StartMs, b.StartMs) })
	return result
}

func readSpokenPart(row db.Scanner) (part spokenPart, err error) {
	var relative, title, collection string
	err = row.Scan(&part.id, &part.book, &relative, &part.disc, &part.track, &title, &collection)
	part.date = storyDate(title, path.Base(relative), collection)
	part.fileOrder = naturalFileOrder(path.Base(relative))
	return
}
