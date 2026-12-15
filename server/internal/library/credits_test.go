package library

import (
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestSpokenCredits(t *testing.T) {
	artist := "Collection artist"
	for _, value := range []string{"-1", "NaN", "Inf", "12x"} {
		book := apigen.LibraryBook{Artist: &artist}
		spokenCredits(&book, `{"SERIES":["Series"],"series_number":["`+value+`"],"READ BY":[""," Voice "]}`)
		if book.Author != &artist || book.SeriesIndex != nil || book.Narrator == nil || *book.Narrator != "Voice" {
			t.Fatalf("credits for %s: %+v", value, book)
		}
	}
	book := apigen.LibraryBook{}
	spokenCredits(&book, `{"author":["Writer"],"series":["Name"],"SeriesIndex":["0"]}`)
	if book.SeriesIndex == nil || *book.SeriesIndex != 0 || book.Author == nil || *book.Author != "Writer" {
		t.Fatalf("prequel = %+v", book)
	}
}

func TestAlternateSeriesTags(t *testing.T) {
	for _, raw := range []string{
		`{"series":["Title"],"series-part":["3"]}`,
		`{"movementname":["Title"],"movement":["3"]}`,
	} {
		book := apigen.LibraryBook{}
		spokenCredits(&book, raw)
		if book.Series == nil || *book.Series != "Title" || book.SeriesIndex == nil || *book.SeriesIndex != 3 {
			t.Fatalf("series tags = %+v", book)
		}
	}
}
