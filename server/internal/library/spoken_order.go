package library

import (
	"cmp"
	"encoding/hex"
	"fmt"
	"math"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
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

func compareSpokenParts(a, b apigen.LibrarySong) int {
	number := func(tag *int, fallback int) int {
		if tag == nil {
			return fallback
		}
		return *tag
	}
	return cmp.Or(
		cmp.Compare(number(a.Track.DiscNumber, 1), number(b.Track.DiscNumber, 1)),
		cmp.Compare(number(a.Track.TrackNumber, math.MaxInt), number(b.Track.TrackNumber, math.MaxInt)),
		cmp.Compare(*a.FileOrder, *b.FileOrder),
		cmp.Compare(a.Track.Id, b.Track.Id),
	)
}
