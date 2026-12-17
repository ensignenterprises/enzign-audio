package library

import (
	"context"
	"encoding/json"
	"path"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// Items holds summaries of library items, keyed by ID. IDs that are not in
// the catalog are absent. Track media URLs are left empty for the caller.
type Items struct {
	Albums map[string]apigen.LibraryAlbum
	Books  map[string]apigen.LibraryBook
	Tracks map[string]apigen.LibraryTrack
}

// Items looks up albums, books and tracks by ID for features that keep
// references to them, such as favorites and playlists.
func (s *Service) Items(ctx context.Context, albumIDs, bookIDs, trackIDs []string) (Items, error) {
	return s.store.items(ctx, albumIDs, bookIDs, trackIDs)
}

func jsonIDs(ids []string) string {
	if ids == nil {
		ids = []string{}
	}
	data, _ := json.Marshal(ids) // a []string always marshals
	return string(data)
}

func readListedTrack(row scanner) (apigen.LibraryTrack, error) {
	return readTrackColumns(row)
}

func readTrackColumns(row scanner, extra ...any) (track apigen.LibraryTrack, err error) {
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

func readSong(row scanner) (song apigen.LibrarySong, err error) {
	var relative string
	song.Track, err = readTrackColumns(row, &song.RootId, &relative)
	song.Folders = musicFolders(relative)
	song.FileOrder = new(naturalFileOrder(path.Base(relative)))
	return song, err
}

func musicFolders(relative string) []string {
	parts := strings.Split(relative, "/")
	return parts[:len(parts)-1]
}
