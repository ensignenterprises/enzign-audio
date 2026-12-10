package library

import (
	"cmp"
	"path"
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
}

type fileStamp struct {
	size, mtime, ctime int64
	identity           string
}

type indexedFile struct {
	path string
	fileStamp
	probe.Result
}

type catalogFile struct {
	rootID, path, id, albumID, albumKey, bookID string
	fileStamp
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
		if isSingleBook(f.path) {
			return collection{"file:" + f.path, f.title(), artist}
		}
		return collection{key, cmp.Or(f.Tags.Album, folderName), artist}
	}
	if f.Tags.Album != "" && artist != "" {
		key = "tags:" + strconv.Quote(strings.ToLower(artist)) + ":" + strings.ToLower(f.Tags.Album)
	} else {
		key = "root:" + r.id + ":" + key
	}
	return collection{key, cmp.Or(f.Tags.Album, folderName), artist}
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

func readCatalogFile(row scanner) (file catalogFile, err error) {
	err = row.Scan(&file.rootID, &file.path, &file.id, &file.size, &file.mtime,
		&file.ctime, &file.identity, &file.albumID, &file.albumKey, &file.bookID, &file.invalid)
	return file, err
}
