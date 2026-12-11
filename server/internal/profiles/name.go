package profiles

import (
	"strings"
	"unicode/utf8"

	"golang.org/x/text/cases"
	"golang.org/x/text/unicode/norm"
)

// normalizeName trims a display name and reports whether it can be stored.
func normalizeName(name string) (string, bool) {
	name = strings.TrimSpace(name)
	if name == "" || !utf8.ValidString(name) || utf8.RuneCountInString(name) > 64 ||
		strings.ContainsRune(name, 0) {
		return name, false
	}
	_, ok := foldName(name)
	return name, ok
}

// nameKey is the uniqueness key for a name that normalizeName accepted.
func nameKey(name string) string {
	key, _ := foldName(name)
	return key
}

// combiningGraphemeJoiner is U+034F, which Go's normalizer inserts into runs
// of more than 30 non-starters (the UAX #15 stream-safe format).
const combiningGraphemeJoiner = "\u034f"

// foldName returns a canonical caseless match key (Unicode D145). Decomposing
// before folding keeps combining marks on the right letter when folding splits
// a character, such as a Greek iota subscript. It reports false when a step
// inserted a joiner: the key would then differ between canonically equivalent
// names, or collide with a name that holds that joiner literally.
func foldName(name string) (string, bool) {
	joiners := strings.Count(name, combiningGraphemeJoiner)
	ok := true
	step := func(s string) string {
		if n := strings.Count(s, combiningGraphemeJoiner); n > joiners {
			ok = false
		} else {
			joiners = n
		}
		return s
	}
	key := step(norm.NFC.String(step(cases.Fold().String(step(norm.NFD.String(name))))))
	return key, ok
}
