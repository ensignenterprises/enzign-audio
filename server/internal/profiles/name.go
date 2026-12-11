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
	return name, name != "" && utf8.ValidString(name) &&
		utf8.RuneCountInString(name) <= 64 && !strings.ContainsRune(name, 0) &&
		combiningRunsShort(name)
}

// maxCombiningRun bounds consecutive combining marks. Real names never come
// close, and Go's normalizer inserts U+034F into runs past 30 (UAX #15 stream-
// safe format), which would break canonical matching in nameKey.
const maxCombiningRun = 16

// combiningRunsShort reports whether every run of non-starters in the
// compatibility decomposition of name is at most maxCombiningRun long.
func combiningRunsShort(name string) bool {
	run := 0
	for _, r := range norm.NFKD.String(name) {
		if norm.NFKD.PropertiesString(string(r)).CCC() == 0 {
			run = 0
		} else if run++; run > maxCombiningRun {
			return false
		}
	}
	return true
}

// nameKey is the uniqueness key: a canonical caseless match (Unicode D145).
// Decomposing before folding keeps combining marks on the right letter when
// folding splits a character, such as a Greek iota subscript.
func nameKey(name string) string {
	return norm.NFC.String(cases.Fold().String(norm.NFD.String(name)))
}
