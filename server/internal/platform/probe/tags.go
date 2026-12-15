package probe

import (
	"maps"
	"slices"
	"strconv"
	"strings"
)

// Tags holds common metadata independent of the file format. Missing or
// invalid numbers are zero, and missing text is empty.
type Tags struct {
	GainDB      *float64 `json:",omitempty"`
	Title       string
	Artist      string
	Album       string
	AlbumArtist string
	Track       int
	TrackTotal  int
	Disc        int
	DiscTotal   int
	Year        int
	Genre       string
}

func normalizeTags(format, audio map[string]string) Tags {
	sources := []map[string]string{normalizedKeys(format), normalizedKeys(audio)}
	get := func(keys ...string) string {
		for _, tags := range sources {
			for _, key := range keys {
				if tags[key] != "" {
					return tags[key]
				}
			}
		}
		return ""
	}
	tags := Tags{
		Title:       get("title", "tit2", "©nam"),
		Artist:      get("artist", "tpe1", "©art"),
		Album:       get("album", "talb", "©alb"),
		AlbumArtist: get("albumartist", "tpe2", "aart"),
		Genre:       get("genre", "tcon", "©gen"),
	}
	tags.Track, tags.TrackTotal = numberPair(get("track", "tracknumber", "trck", "trkn"))
	if tags.TrackTotal == 0 {
		tags.TrackTotal = int(positiveInt(get("tracktotal", "totaltracks"), 32))
	}
	tags.Disc, tags.DiscTotal = numberPair(get("disc", "discnumber", "disk", "disknumber", "tpos"))
	if tags.DiscTotal == 0 {
		tags.DiscTotal = int(positiveInt(get("disctotal", "totaldiscs", "disktotal", "totaldisks"), 32))
	}
	date := get("date", "year", "tdrc", "tyer", "©day")
	if len(date) >= 4 {
		year, _ := strconv.ParseUint(date[:4], 10, 16)
		tags.Year = int(year)
	}
	return tags
}

func normalizedKeys(raw map[string]string) map[string]string {
	tags := make(map[string]string, len(raw))
	separators := strings.NewReplacer(" ", "", "_", "", "-", "")
	// Sort exact keys to resolve differently spelled duplicates consistently.
	for _, key := range slices.Sorted(maps.Keys(raw)) {
		canonical := separators.Replace(strings.ToLower(key))
		if tags[canonical] == "" {
			tags[canonical] = strings.TrimSpace(raw[key])
		}
	}
	return tags
}

func numberPair(s string) (number, total int) {
	first, second, _ := strings.Cut(s, "/")
	return int(positiveInt(first, 32)), int(positiveInt(second, 32))
}

func positiveInt(s string, bits int) int64 {
	n, err := strconv.ParseInt(strings.TrimSpace(s), 10, bits)
	if err != nil || n < 0 {
		return 0
	}
	return n
}
