package probe

import (
	"io"
	"strings"

	"github.com/dhowden/tag"
)

// maxTagText drops lyrics and other long texts the catalog has no use for.
const maxTagText = 4096

// id3Names maps ID3v2.2 to v2.4 text frames to the names FFprobe reports.
var id3Names = map[string]string{
	"TIT2": "title", "TT2": "title",
	"TPE1": "artist", "TP1": "artist",
	"TPE2": "album_artist", "TP2": "album_artist",
	"TPE3": "performer", "TP3": "performer",
	"TALB": "album", "TAL": "album",
	"TRCK": "track", "TRK": "track",
	"TPOS": "disc", "TPA": "disc",
	"TDRC": "date", "TYER": "date", "TYE": "date",
	"TCOM": "composer", "TCM": "composer",
	"TPUB": "publisher", "TPB": "publisher",
	"TIT1": "grouping", "TT1": "grouping",
	"TIT3": "subtitle", "TT3": "subtitle",
}

// readTags adds the ID3 or Vorbis tags and the cover found in r. Missing or
// broken tags leave the file playable without them.
func (a *nativeAudio) readTags(r io.ReadSeeker) {
	found, err := tag.ReadFrom(r)
	if err != nil {
		return
	}
	id3 := strings.HasPrefix(string(found.Format()), "ID3")
	for key, value := range found.Raw() {
		switch v := value.(type) {
		case string:
			if id3 {
				name, known := id3Names[key]
				if !known {
					continue
				}
				key = name
			}
			a.setTag(key, v)
		case *tag.Comm: // User-defined text such as NARRATOR or SERIES.
			if strings.HasPrefix(key, "TXX") {
				a.setTag(v.Description, v.Text)
			}
		}
	}
	if found.Format() == tag.ID3v1 {
		a.setTag("title", found.Title())
		a.setTag("artist", found.Artist())
		a.setTag("album", found.Album())
	}
	// Genre resolves ID3's numeric references.
	a.setTag("genre", found.Genre())
	if picture := found.Picture(); picture != nil && len(a.cover) == 0 {
		a.cover = picture.Data
	}
}

func (a *nativeAudio) setTag(name, value string) {
	name = strings.TrimSpace(name)
	value = strings.TrimSpace(strings.TrimRight(value, "\x00"))
	switch strings.ToLower(name) {
	case "", "vendor", "metadata_block_picture", "coverart":
		return
	}
	if value == "" || len(value) > maxTagText {
		return
	}
	// ID3v2.4 and Vorbis separate several values with NUL.
	a.tags[name] = strings.ReplaceAll(value, "\x00", "; ")
}
