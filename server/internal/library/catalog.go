package library

import (
	"cmp"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

type root struct {
	config.LibraryRoot
	id string
	// managed roots come from start-up settings and cannot be removed by an app.
	managed bool
}

type fileStamp struct {
	size, mtime, ctime int64
}

type indexedFile struct {
	path, identity string
	fileStamp
	probe.Result
}

type catalogFile struct {
	path, id, identity string
	fileStamp
	gainDB  *float64
	invalid bool
	reprobe bool // set when grouping rules change; the next scan re-reads the file
}

type fileChange struct {
	file    indexedFile
	seenID  string
	invalid bool
}

type collection struct {
	key, title, artist string
}

func (f indexedFile) collection(r root) collection {
	folder := path.Dir(f.path)
	folderName := path.Base(folder)
	if folder == "." {
		// The configured root's name is useful for flat collections. Use
		// a generic name for filesystem roots, which have no folder name.
		folderName = rootName(r.Path)
	}
	artist := cmp.Or(f.Tags.AlbumArtist, f.Tags.Artist)
	key := "folder:" + folder
	if r.Kind == config.Spoken {
		if folder == "." && isSingleBook(f.path) {
			return collection{"file:" + f.path, f.title(), artist}
		}
		return collection{key, cmp.Or(f.Tags.Album, folderName), artist}
	}
	switch {
	case f.Tags.Album != "" && f.Tags.AlbumArtist != "":
		key = "tags:" + strconv.Quote(strings.ToLower(f.Tags.AlbumArtist)) + ":" + strings.ToLower(f.Tags.Album)
	case f.Tags.Album != "":
		// Without an album artist, each track's own artist may differ (a
		// compilation or soundtrack), so the folder holds the album together.
		key = "album:" + r.id + ":" + strconv.Quote(albumFolder(folder)) + ":" + strings.ToLower(f.Tags.Album)
	default:
		key = "root:" + r.id + ":" + key
	}
	return collection{key, cmp.Or(f.Tags.Album, folderName), artist}
}

// variousArtists is shown for an album whose tracks name different artists.
const variousArtists = "Various Artists"

var discFolder = regexp.MustCompile(`^(?i)(cd|dis[ck])[ _.-]*\d+$`)

// albumFolder treats "Album/CD1" and "Album/Disc 2" as the same album.
func albumFolder(folder string) string {
	if discFolder.MatchString(path.Base(folder)) {
		return path.Dir(folder)
	}
	return folder
}

func isSingleBook(name string) bool { return strings.EqualFold(path.Ext(name), ".m4b") }

func (f indexedFile) title() string {
	return cmp.Or(f.Tags.Title, strings.TrimSuffix(path.Base(f.path), path.Ext(f.path)))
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

func optional[T comparable](value T) *T {
	var zero T
	if value == zero {
		return nil
	}
	return &value
}
