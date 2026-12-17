package browse

import (
	"cmp"
	"encoding/hex"
	"fmt"
	"math"
	"slices"
	"strings"
)

// Text bytes are hex encoded. An ASCII digit run compares first by its
// significant length, then by its digits, without parsing it as an integer.
func naturalFileOrder(name string) string {
	name = strings.ToLower(name)
	var key strings.Builder
	for i := 0; i < len(name); {
		if name[i] < '0' || name[i] > '9' {
			key.WriteString(hex.EncodeToString([]byte{name[i]}))
			i++
			continue
		}
		end := i + 1
		for end < len(name) && name[end] >= '0' && name[end] <= '9' {
			end++
		}
		digits := strings.TrimLeft(name[i:end], "0")
		fmt.Fprintf(&key, "30%016x%s", len(digits), digits)
		i = end
	}
	return key.String()
}

type spokenPart struct {
	id, book, fileOrder, date string
	disc, track               *int
}

func compareSpokenParts(a, b spokenPart) int {
	number := func(tag *int, fallback int) int {
		if tag == nil {
			return fallback
		}
		return *tag
	}
	return cmp.Or(
		cmp.Compare(a.date, b.date),
		cmp.Compare(number(a.disc, 1), number(b.disc, 1)),
		cmp.Compare(number(a.track, math.MaxInt), number(b.track, math.MaxInt)),
		cmp.Compare(a.fileOrder, b.fileOrder),
		cmp.Compare(a.id, b.id),
	)
}

func orderSpokenParts(parts []spokenPart) map[string][]string {
	slices.SortFunc(parts, compareSpokenParts)
	order := make(map[string][]string)
	for _, part := range parts {
		order[part.book] = append(order[part.book], part.id)
	}
	return order
}
