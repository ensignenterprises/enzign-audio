package browse

import (
	"encoding/json"
	"maps"
	"math"
	"slices"
	"strconv"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"golang.org/x/text/unicode/norm"
)

// Use the same first part as the book title. Raw tags are already indexed,
// so previously scanned books gain credits without a full rescan.
func spokenCredits(book *apigen.LibraryBook, raw string) {
	book.Author = book.Artist
	var fields map[string][]string
	if err := json.Unmarshal([]byte(raw), &fields); err != nil {
		return
	}
	tags := map[string]string{}
	clean := strings.NewReplacer(" ", "", "_", "", "-", "")
	for _, key := range slices.Sorted(maps.Keys(fields)) {
		name := clean.Replace(strings.ToLower(key))
		for _, v := range fields[key] {
			if tags[name] == "" {
				tags[name] = norm.NFC.String(strings.TrimSpace(v))
			}
		}
	}
	get := func(names ...string) string {
		for _, name := range names {
			if tags[name] != "" {
				return tags[name]
			}
		}
		return ""
	}
	if author := get("author", "writer"); author != "" {
		book.Author = &author
	}
	book.Narrator = optional(get("narrator", "readby", "performer"))
	book.Series = optional(get("series", "seriesname", "show", "tvshow", "movementname"))
	if book.Series == nil {
		return
	}
	value := get("seriesindex", "seriesposition", "seriesnumber", "seriespart", "partinseries", "movementnumber", "movement")
	if index, err := strconv.ParseFloat(value, 64); err == nil && index >= 0 && !math.IsInf(index, 0) {
		book.SeriesIndex = &index
	}
}

func optional[T comparable](value T) *T {
	var zero T
	if value == zero {
		return nil
	}
	return &value
}
