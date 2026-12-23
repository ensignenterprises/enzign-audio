package probe

import (
	"bytes"
	"encoding/binary"
	"io"
	"strconv"
	"strings"
	"unicode/utf16"
)

const (
	// maxTagText drops lyrics and other long texts the catalog has no use for.
	maxTagText = 4096
	// maxTag bounds the memory one tag can take, pictures included.
	maxTag     = 32 << 20
	maxID3Tags = 8
	id3Header  = 10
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
	"TCON": "genre", "TCO": "genre",
	"TCOM": "composer", "TCM": "composer",
	"TPUB": "publisher", "TPB": "publisher",
	"TIT1": "grouping", "TT1": "grouping",
	"TIT3": "subtitle", "TT3": "subtitle",
}

func (a *nativeAudio) setTag(name, value string) {
	name = strings.TrimSpace(name)
	value = strings.TrimSpace(strings.TrimRight(value, "\x00"))
	if name != "" && value != "" && len(value) <= maxTagText {
		a.tags[name] = value
	}
}

// setNewTag keeps an earlier value, so the first frame and the first tag win,
// as in FFprobe.
func (a *nativeAudio) setNewTag(name, value string) {
	if a.tags[strings.TrimSpace(name)] == "" {
		a.setTag(name, value)
	}
}

// readLeadingID3 adds the ID3v2 tags in front of the audio, or without one the
// ID3v1 tag behind it.
func (a *nativeAudio) readLeadingID3(file *io.SectionReader) {
	for _, r := range a.id3 {
		a.readID3(r)
	}
	b := make([]byte, 128)
	if n, _ := file.ReadAt(b, max(0, file.Size()-128)); len(a.id3) == 0 && n == 128 && string(b[:3]) == "TAG" {
		a.setTag("title", latin1(b[3:33]))
		a.setTag("artist", latin1(b[33:63]))
		a.setTag("album", latin1(b[63:93]))
		a.setTag("date", latin1(b[93:97]))
		if b[125] == 0 && b[126] != 0 {
			a.setTag("track", strconv.Itoa(int(b[126])))
		}
		if int(b[127]) < len(id3Genres) {
			a.setTag("genre", id3Genres[b[127]])
		}
	}
}

// readID3 adds the text and cover of the ID3v2 tag at the start of r. It reads
// each byte a fixed number of times, and a broken tag keeps what came before
// the damage.
func (a *nativeAudio) readID3(r *io.SectionReader) {
	if r.Size() <= id3Header || r.Size() > maxTag {
		return
	}
	b := make([]byte, r.Size())
	if n, _ := r.ReadAt(b, 0); n < len(b) || string(b[:3]) != "ID3" {
		return
	}
	version, flags := b[3], b[5]
	b = b[id3Header:]
	resynced := flags&0x80 != 0
	if resynced && version < 4 {
		b = resync(b)
	}
	if flags&0x40 != 0 { // An extended header, or in v2.2 an unknown compression.
		if version == 2 || len(b) < 4 {
			return
		}
		size := uint64(binary.BigEndian.Uint32(b)) + 4
		if version == 4 {
			size = uint64(syncsafe(b))
		}
		if size > uint64(len(b)) {
			return
		}
		b = b[size:]
	}
	for {
		frame, rest, ok := nextID3Frame(b, version)
		if !ok {
			return
		}
		if version == 4 && resynced && !frame.resync {
			frame.data = resync(frame.data)
		}
		a.readFrame(frame)
		b = rest
	}
}

type id3Frame struct {
	name   string
	data   []byte
	resync bool // Already undone.
}

func nextID3Frame(b []byte, version byte) (frame id3Frame, rest []byte, ok bool) {
	header := id3Header
	if version == 2 {
		header = 6
	}
	if len(b) <= header || b[0] == 0 { // Padding.
		return frame, nil, false
	}
	var size int64
	switch version {
	case 2:
		frame.name = string(b[:3])
		size = int64(b[3])<<16 | int64(b[4])<<8 | int64(b[5])
	case 3:
		frame.name = string(b[:4])
		size = int64(binary.BigEndian.Uint32(b[4:]))
	case 4:
		frame.name = string(b[:4])
		size = v24Size(b)
	default:
		return frame, nil, false
	}
	if size > int64(len(b)-header) {
		return frame, nil, false
	}
	end := header + int(size)
	frame.data = b[header:end]
	if version > 2 {
		frame.unwrap(version, b[9])
	}
	return frame, b[end:], true
}

// unwrap undoes a frame's own format flags. A compressed or encrypted frame
// loses its data; none of the frames read here need either.
func (f *id3Frame) unwrap(version, flags byte) {
	grouped, unreadable, sized := flags&0x20 != 0, flags&0xc0 != 0, false
	if version == 4 {
		grouped, unreadable, sized = flags&0x40 != 0, flags&0x0c != 0, flags&0x01 != 0
	}
	skip := 0
	if grouped {
		skip++
	}
	if sized {
		skip += 4
	}
	if unreadable || skip > len(f.data) {
		f.data = nil
		return
	}
	f.data = f.data[skip:]
	if version == 4 && flags&0x02 != 0 {
		f.data, f.resync = resync(f.data), true
	}
}

func syncsafe(b []byte) uint32 {
	return uint32(b[0]&0x7f)<<21 | uint32(b[1]&0x7f)<<14 | uint32(b[2]&0x7f)<<7 | uint32(b[3]&0x7f)
}

// v24Size reads a v2.4 frame's size. Old iTunes versions wrote a plain number
// there, which shows when only that reading leads to another frame.
func v24Size(b []byte) int64 {
	plain, safe := int64(binary.BigEndian.Uint32(b[4:])), int64(syncsafe(b[4:]))
	if plain == safe {
		return safe
	}
	leads := func(size int64) bool {
		at := size + id3Header
		if at >= int64(len(b)) {
			return at == int64(len(b))
		}
		next := b[at:min(int64(len(b)), at+4)]
		return len(bytes.Trim(next, "\x00")) == 0 || len(next) == 4 && frameName(next)
	}
	if binary.BigEndian.Uint32(b[4:])&0x80808080 != 0 || !leads(safe) && leads(plain) {
		return plain
	}
	return safe
}

func frameName(b []byte) bool {
	return !bytes.ContainsFunc(b, func(r rune) bool { return (r < 'A' || r > 'Z') && (r < '0' || r > '9') })
}

// resync removes the zero bytes that keep a tag from looking like audio.
func resync(b []byte) []byte { return bytes.ReplaceAll(b, []byte{0xff, 0}, []byte{0xff}) }

func (a *nativeAudio) readFrame(f id3Frame) {
	switch {
	case f.name == "APIC" || f.name == "PIC":
		a.readID3Picture(f)
	case len(f.data) < 2 || len(f.data) > 4*maxTagText:
	case f.name == "TXXX" || f.name == "TXX": // Named by its description, such as NARRATOR.
		name, value := id3Text(f.data[0], f.data[1:])
		text, _ := id3Text(f.data[0], value)
		a.setNewTag(name, text)
	case id3Names[f.name] != "":
		text, _ := id3Text(f.data[0], f.data[1:])
		if id3Names[f.name] == "genre" {
			text = genreName(text)
		}
		a.setNewTag(id3Names[f.name], text)
	}
}

func (a *nativeAudio) readID3Picture(f id3Frame) {
	if len(a.cover) > 0 || len(f.data) < 6 {
		return
	}
	encoding, b := f.data[0], f.data[1:]
	if f.name == "PIC" {
		b = b[3:] // A three-letter format.
	} else {
		media, rest, ok := bytes.Cut(b, []byte{0})
		if !ok || string(media) == "-->" { // A link instead of a picture.
			return
		}
		b = rest
	}
	if len(b) > 1 {
		_, a.cover = id3Text(encoding, b[1:]) // The picture follows its kind and description.
	}
}

// id3Text decodes the text up to its terminator and returns what follows.
func id3Text(encoding byte, b []byte) (text string, rest []byte) {
	if encoding != 1 && encoding != 2 {
		value, rest, _ := bytes.Cut(b, []byte{0})
		if encoding == 0 {
			return latin1(value), rest
		}
		return strings.ToValidUTF8(string(value), ""), rest
	}
	end := 0
	for end+1 < len(b) && (b[end] != 0 || b[end+1] != 0) {
		end += 2
	}
	rest = b[min(len(b), end+2):]
	if end > 4*maxTagText {
		return "", rest
	}
	return utf16Text(b[:end], encoding == 2), rest
}

// utf16Text honors a byte order mark. Without one, ID3 text with a mark
// missing is little-endian in practice.
func utf16Text(b []byte, bigEndian bool) string {
	if len(b) >= 2 && (b[0] == 0xfe && b[1] == 0xff || b[0] == 0xff && b[1] == 0xfe) {
		bigEndian = b[0] == 0xfe
		b = b[2:]
	}
	var order binary.ByteOrder = binary.LittleEndian
	if bigEndian {
		order = binary.BigEndian
	}
	units := make([]uint16, len(b)/2)
	for i := range units {
		units[i] = order.Uint16(b[2*i:])
	}
	return string(utf16.Decode(units))
}

func latin1(b []byte) string {
	b, _, _ = bytes.Cut(b, []byte{0})
	runes := make([]rune, len(b))
	for i, c := range b {
		runes[i] = rune(c)
	}
	return string(runes)
}

// genreName resolves a reference such as "17" or "(17)Rock" to its name.
func genreName(text string) string {
	number, _, bracketed := strings.Cut(strings.TrimPrefix(text, "("), ")")
	if bracketed != strings.HasPrefix(text, "(") {
		return text
	}
	if n, err := strconv.Atoi(strings.TrimSpace(number)); err == nil && n >= 0 && n < len(id3Genres) {
		return id3Genres[n]
	}
	return text
}
