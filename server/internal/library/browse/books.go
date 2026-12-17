package browse

import (
	"cmp"
	"context"
	"maps"
	"path"
	"slices"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type storyLocation struct{ rootID, folder string }

func (loc storyLocation) reference() *apigen.LibraryStoryFolder {
	return &apigen.LibraryStoryFolder{RootId: loc.rootID, Path: loc.folder, Name: path.Base(loc.folder)}
}

type indexedBook struct {
	book     apigen.LibraryBook
	location storyLocation
	first    spokenPart
	playable bool
}

func scanBookPart(row db.Scanner, books map[string]*indexedBook) error {
	var part spokenPart
	var loc storyLocation
	var relative, trackTitle, title string
	var artist *string
	var duration int64
	var cover, invalid bool
	if err := row.Scan(&part.book, &part.id, &loc.rootID, &relative, &part.disc, &part.track,
		&trackTitle, &title, &artist, &duration, &cover, &invalid); err != nil {
		return err
	}
	part.date = storyDate(trackTitle, path.Base(relative), title)
	part.fileOrder = naturalFileOrder(path.Base(relative))
	b := books[part.book]
	if b == nil {
		b = &indexedBook{book: apigen.LibraryBook{Id: part.book}}
		books[part.book] = b
	}
	b.addPart(part, loc, relative, title, artist, !invalid)
	b.book.PartCount++
	b.book.DurationMs += duration
	b.book.HasCover = b.book.HasCover || cover
	return nil
}

func booksByFirstTrack(books []*indexedBook) (map[string]*indexedBook, []string) {
	byTrack := make(map[string]*indexedBook, len(books))
	ids := make([]string, 0, len(books))
	for _, b := range books {
		byTrack[b.first.id] = b
		ids = append(ids, b.first.id)
	}
	return byTrack, ids
}

func (b *indexedBook) addPart(part spokenPart, loc storyLocation, relative, title string, artist *string, playable bool) {
	if b.book.PartCount != 0 {
		if b.playable && !playable {
			return
		}
		if b.playable == playable && compareSpokenParts(part, b.first) >= 0 {
			return
		}
	}
	loc.folder = path.Dir(relative)
	b.first, b.location, b.playable = part, loc, playable
	b.book.Title, b.book.Artist = title, artist
}

func bookPage(books map[string]*indexedBook, limit, offset int) []*indexedBook {
	counts := make(map[storyLocation]int)
	for _, b := range books {
		if b.playable && b.location.folder != "." {
			counts[b.location]++
		}
	}
	items := slices.Collect(maps.Values(books))
	slices.SortFunc(items, func(a, b *indexedBook) int {
		return cmp.Or(cmp.Compare(a.first.date, b.first.date), cmp.Compare(strings.ToLower(a.book.Title), strings.ToLower(b.book.Title)), cmp.Compare(a.book.Id, b.book.Id))
	})
	start := min(offset, len(items))
	page := items[start:min(start+limit+1, len(items))]
	for _, b := range page {
		if b.playable && counts[b.location] > 1 {
			b.book.Folder = b.location.reference()
		}
	}
	return page
}

func validStoryFolder(folder string) bool {
	return folder != "." && folder != ".." && !path.IsAbs(folder) && path.Clean(folder) == folder && !strings.HasPrefix(folder, "../")
}

func orderedFolderBooks(books map[string]*indexedBook) []*indexedBook {
	ordered := make([]*indexedBook, 0, len(books))
	for _, b := range books {
		if b.playable {
			ordered = append(ordered, b)
		}
	}
	slices.SortFunc(ordered, func(a, b *indexedBook) int { return compareSpokenParts(a.first, b.first) })
	return ordered
}

func storyFolderDetail(loc storyLocation, books []*indexedBook, parts map[string][]apigen.LibraryTrack) apigen.LibraryStoryFolderDetail {
	ref := loc.reference()
	detail := apigen.LibraryStoryFolderDetail{Folder: *ref, Stories: make([]apigen.LibraryBookDetail, 0, len(books))}
	for _, b := range books {
		b.book.Folder = ref
		detail.Stories = append(detail.Stories, apigen.LibraryBookDetail{Book: b.book, Parts: parts[b.book.Id]})
	}
	return detail
}

func annotateSpokenSongs(ctx context.Context, q db.Querier, songs []apigen.LibrarySong) ([]apigen.LibrarySong, error) {
	seen := make(map[string]bool)
	var ids []string
	for _, song := range songs {
		id := *song.Track.BookId
		if !seen[id] {
			seen[id] = true
			ids = append(ids, id)
		}
	}
	books, err := readBooksByID(ctx, q, ids)
	if err != nil {
		return nil, err
	}
	order, err := orderedSpoken(ctx, q, ids)
	if err != nil {
		return nil, err
	}
	folderIndices := make(map[storyLocation]map[string]int)
	partIndices := make(map[string]int, len(songs))
	for _, tracks := range order {
		for index, id := range tracks {
			partIndices[id] = index
		}
	}
	for i := range songs {
		indexed := books[*songs[i].Track.BookId]
		loc := indexed.location
		indices, ok := folderIndices[loc]
		if !ok {
			folderBooks, err := readFolderBooks(ctx, q, loc)
			if err != nil {
				return nil, err
			}
			indices = make(map[string]int, len(folderBooks))
			for index, book := range orderedFolderBooks(folderBooks) {
				indices[book.book.Id] = index
			}
			folderIndices[loc] = indices
		}
		if index, ok := indices[indexed.book.Id]; ok {
			songs[i].FolderStoryIndex = new(index)
		}
		book := indexed.book
		songs[i].Track.Collection = &book.Title
		if book.Author != nil {
			songs[i].Track.Artist = book.Author
		}
		songs[i].PartIndex = new(partIndices[songs[i].Track.Id])
	}
	return songs, nil
}

func tracksByBook(tracks []apigen.LibraryTrack, order map[string][]string) map[string][]apigen.LibraryTrack {
	byID := make(map[string]apigen.LibraryTrack, len(tracks))
	for _, track := range tracks {
		byID[track.Id] = track
	}
	parts := make(map[string][]apigen.LibraryTrack, len(order))
	for book, ids := range order {
		for _, id := range ids {
			parts[book] = append(parts[book], byID[id])
		}
	}
	return parts
}
