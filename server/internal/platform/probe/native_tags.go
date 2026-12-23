package probe

import (
	"io"
	"slices"
	"strings"

	"github.com/dhowden/tag"
)

const (
	// maxTagText drops lyrics and other long texts the catalog has no use for.
	maxTagText = 4096
	// maxTag bounds the memory one tag can take, pictures included.
	maxTag     = 32 << 20
	maxID3Tags = 8
)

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

// readLeadingID3 adds the tags in front of the audio, or an ID3v1 tag behind
// it. The first tag wins, as players show it.
func (a *nativeAudio) readLeadingID3(file *io.SectionReader) {
	for _, r := range slices.Backward(a.id3) {
		a.readID3(r)
	}
	if len(a.id3) == 0 && file.Size() > 128 {
		a.readID3(io.NewSectionReader(file, file.Size()-128, 128))
	}
}

// readID3 adds the text and cover of the one ID3 tag in r. The library trusts
// the sizes inside a tag, so r must hold nothing else. Missing or broken tags
// leave the file playable without them.
func (a *nativeAudio) readID3(r *io.SectionReader) {
	if r.Size() > maxTag {
		return
	}
	found, err := tag.ReadFrom(r)
	if err != nil || !strings.HasPrefix(string(found.Format()), "ID3") {
		return
	}
	for key, value := range found.Raw() {
		switch v := value.(type) {
		case string:
			if name, known := id3Names[key]; known {
				a.setTag(name, v)
			}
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
	if picture := found.Picture(); picture != nil && len(picture.Data) > 0 {
		a.cover = picture.Data
	}
}

func (a *nativeAudio) setTag(name, value string) {
	name = strings.TrimSpace(name)
	value = strings.TrimSpace(strings.TrimRight(value, "\x00"))
	if name == "" || value == "" || len(value) > maxTagText {
		return
	}
	// ID3v2.4 separates several values with NUL.
	a.tags[name] = strings.ReplaceAll(value, "\x00", "; ")
}
