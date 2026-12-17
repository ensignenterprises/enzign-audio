package library

import (
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"

	"golang.org/x/text/unicode/norm"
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

func readAlbum(row scanner) (album apigen.LibraryAlbum, err error) {
	err = row.Scan(&album.Id, &album.Title, &album.Artist, &album.TrackCount, &album.HasCover)
	return album, err
}

func readBook(row scanner) (book apigen.LibraryBook, err error) {
	var raw string
	err = row.Scan(&book.Id, &book.Title, &book.Artist, &book.PartCount, &book.DurationMs, &book.HasCover, &raw)
	if err == nil {
		spokenCredits(&book, raw)
	}
	return book, err
}

func readArtist(row scanner) (artist apigen.LibraryArtist, err error) {
	err = row.Scan(&artist.Id, &artist.Name)
	return artist, err
}

type scanner interface{ Scan(...any) error }
