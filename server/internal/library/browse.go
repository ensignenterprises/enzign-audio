package library

import (
	"strings"
	"unicode"
	"unicode/utf8"

	"golang.org/x/text/unicode/norm"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

type page struct{ limit, offset int }

func newPage(limit, offset *int) (page, error) {
	p := page{limit: 50}
	if limit != nil {
		p.limit = *limit
	}
	if offset != nil {
		p.offset = *offset
	}
	if p.limit < 1 || p.limit > 100 || p.offset < 0 {
		return page{}, errInvalidPage
	}
	return p, nil
}

func pageItems[T any](p page, items []T) ([]T, *int) {
	if len(items) <= p.limit {
		return items, nil
	}
	next := p.offset + p.limit
	return items[:p.limit], &next
}

const (
	bulkSongs = 1000
	// bulkBytes keeps a page well under the 4 MiB that the apps save of one answer.
	bulkBytes = 2 << 20
)

// bulkLength returns how many of the songs fit in one bulk page, judged by
// their names and chapters. It is at least one, so that paging always goes on.
func bulkLength(songs []apigen.LibrarySong) int {
	size := 0
	for i, song := range songs {
		size += 400 + len(song.Track.Title)
		for _, folder := range song.Folders {
			size += 3 + len(folder)
		}
		for _, chapter := range song.Track.Chapters {
			size += 60 + len(chapter.Title)
		}
		if size > bulkBytes && i > 0 {
			return i
		}
	}
	return len(songs)
}

func searchQuery(input string) (string, error) {
	if utf8.RuneCountInString(input) > 200 {
		return "", errInvalidSearch
	}
	// Construct only quoted prefix terms, so user text cannot become FTS
	// operators, column selectors, or SQL. Match unicode61's token classes.
	words := strings.FieldsFunc(norm.NFC.String(input), func(r rune) bool {
		return !unicode.IsLetter(r) && !unicode.IsNumber(r) && !unicode.Is(unicode.Co, r)
	})
	if len(words) == 0 {
		return "", errInvalidSearch
	}
	for i, word := range words {
		words[i] = `"` + word + `"*`
	}
	return strings.Join(words, " "), nil
}
