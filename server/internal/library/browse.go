package library

import (
	"strings"
	"unicode"
	"unicode/utf8"

	"golang.org/x/text/unicode/norm"
)

// A bulk page stays well under the 4 MiB that the apps save of one answer.
const (
	bulkItems = 1000
	bulkBytes = 2 << 20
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
