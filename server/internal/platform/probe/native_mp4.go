package probe

import (
	"context"
	"encoding/binary"
	"io"
	"slices"
	"strconv"
	"strings"
	"time"
)

const (
	mp4Demuxer = "mov,mp4,m4a,3gp,3g2,mj2" // FFprobe's name for the family.
	maxCover   = 16 << 20
	maxBoxes   = 1 << 18 // A day of two-second fragments.
	// maxChapterTracks bounds the chapter tracks a file can name. One is usual.
	maxChapterTracks = 16
)

// mp4Containers hold the boxes this reader needs.
var mp4Containers = map[string]bool{
	"moov": true, "mdia": true, "minf": true, "stbl": true, "udta": true, "ilst": true, "tref": true, "mvex": true,
}

// mp4Names maps iTunes atoms to the names FFprobe reports.
var mp4Names = map[string]string{
	"\xa9nam": "title", "\xa9ART": "artist", "aART": "album_artist", "\xa9alb": "album", "\xa9day": "date",
	"\xa9gen": "genre", "\xa9wrt": "composer", "\xa9nrt": "narrator", "\xa9grp": "grouping", "\xa9cmt": "comment",
	"desc": "description", "tvsh": "show", "\xa9mvn": "movement_name", "\xa9mvi": "movement_number",
	"trkn": "track", "disk": "disc",
}

var mp4Codecs = map[string]string{
	"mp4a": "aac", "alac": "alac", "fLaC": "flac", "Opus": "opus", ".mp3": "mp3", "ac-3": "ac3", "ec-3": "eac3",
}

// mp4Track is one trak box. The sample tables are read only for chapters.
type mp4Track struct {
	id       uint32
	handler  string
	entry    string
	rate     int
	channels int
	scale    uint32
	sample   uint32   // The default duration of one sample in a fragment.
	chapters []uint32 // IDs of the text tracks that name this track's chapters.
	tables   map[string]*io.SectionReader
}

type mp4Reader struct {
	ctx    context.Context //nolint:containedctx // scoped to one file
	audio  *nativeAudio
	tracks []*mp4Track
	nero   []Chapter
	seen   int
	// fragments are the moof boxes of a fragmented file.
	fragments []*io.SectionReader
}

func (a *nativeAudio) parseMP4(ctx context.Context, r *io.SectionReader) error {
	m := mp4Reader{ctx: ctx, audio: a}
	if err := m.walk(r, 0); err != nil {
		return err
	}
	var sound *mp4Track
	for _, t := range m.tracks {
		if t.handler == "soun" && sound == nil {
			sound = t
		}
	}
	if sound == nil {
		return ErrInvalidMedia
	}
	// Protected files (drms, enca) have no name here and are refused.
	a.Container, a.Codec = mp4Demuxer, mp4Codecs[sound.entry]
	a.SampleRate, a.Channels = sound.rate, sound.channels
	// The movie header of a fragmented file covers its first part at most.
	a.Duration = max(a.Duration, samplesDuration(m.fragmentedLength(sound), int(sound.scale)))
	a.setBitrate(r.Size())
	a.Chapters = m.nero
	for _, t := range m.tracks {
		if t.handler == "text" && slices.Contains(sound.chapters, t.id) {
			if named := t.textChapters(ctx, r); len(named) > 0 {
				a.Chapters = named
				break
			}
		}
	}
	for i := range a.Chapters {
		a.Chapters[i].End = a.Duration
		if i+1 < len(a.Chapters) {
			a.Chapters[i].End = a.Chapters[i+1].Start
		}
	}
	return nil
}

func (m *mp4Reader) walk(r *io.SectionReader, depth int) error {
	return m.eachBox(r, func(kind string, body *io.SectionReader) error {
		if depth > 8 {
			return ErrInvalidMedia
		}
		switch {
		case kind == "trak":
			m.tracks = append(m.tracks, &mp4Track{tables: map[string]*io.SectionReader{}})
			return m.walk(body, depth+1)
		case kind == "moof":
			m.fragments = append(m.fragments, body)
			return nil
		case kind == "trex":
			return m.sampleDefault(body)
		case kind == "meta":
			return m.walk(metaBody(body), depth+1)
		case mp4Containers[kind]:
			if kind == "ilst" {
				return m.readAtoms(body)
			}
			return m.walk(body, depth+1)
		}
		return m.leaf(kind, body)
	})
}

// sampleDefault reads a trex box: a track's defaults for its fragments.
func (m *mp4Reader) sampleDefault(body *io.SectionReader) error {
	b, err := readChunk(body, 16)
	if err != nil {
		return err
	}
	for _, t := range m.tracks {
		if t.id == binary.BigEndian.Uint32(b[4:]) {
			t.sample = binary.BigEndian.Uint32(b[12:])
		}
	}
	return nil
}

// eachBox visits the boxes directly inside r.
func (m *mp4Reader) eachBox(r *io.SectionReader, visit func(kind string, body *io.SectionReader) error) error {
	head := make([]byte, 16)
	for at := int64(0); at+8 <= r.Size(); {
		if err := m.ctx.Err(); err != nil {
			return err
		}
		if m.seen++; m.seen > maxBoxes {
			return ErrInvalidMedia
		}
		n, err := r.ReadAt(head, at)
		if n < 8 {
			return err
		}
		size, header := int64(binary.BigEndian.Uint32(head)), int64(8)
		switch {
		case size == 0:
			size = r.Size() - at
		case size == 1 && n == 16:
			size, header = int64(binary.BigEndian.Uint64(head[8:])), 16 // #nosec G115 -- a negative size is refused below.
		}
		if size < header || size > r.Size()-at {
			return ErrInvalidMedia
		}
		if err := visit(string(head[4:8]), io.NewSectionReader(r, at+header, size-header)); err != nil {
			return err
		}
		at += size
	}
	return nil
}

// metaBody skips the version field MP4 has in a meta box and QuickTime lacks.
func metaBody(body *io.SectionReader) *io.SectionReader {
	b := make([]byte, 8)
	if _, err := body.ReadAt(b, 0); err != nil || string(b[4:]) == "hdlr" {
		return body
	}
	return io.NewSectionReader(body, 4, body.Size()-4)
}

func (m *mp4Reader) leaf(kind string, body *io.SectionReader) error {
	a := m.audio
	switch kind {
	case "ftyp":
		b, err := readChunk(body, 4)
		if err != nil {
			return err
		}
		a.tags["major_brand"] = string(b[:4])
		return nil
	case "mvhd":
		b, err := readChunk(body, 20)
		if err != nil {
			return err
		}
		scale, length := timing(b)
		a.Duration = samplesDuration(length, int(scale))
		return nil
	case "chpl":
		if b, err := readChunk(body, 5); err == nil {
			m.nero = neroChapters(b)
		}
		return nil
	}
	if len(m.tracks) == 0 {
		return nil
	}
	return m.tracks[len(m.tracks)-1].leaf(kind, body)
}

// timing reads the timescale and duration that mvhd and mdhd share.
func timing(b []byte) (scale uint32, length uint64) {
	switch {
	case b[0] == 1 && len(b) >= 32:
		return binary.BigEndian.Uint32(b[20:]), binary.BigEndian.Uint64(b[24:])
	case b[0] == 0 && len(b) >= 20:
		return binary.BigEndian.Uint32(b[12:]), uint64(binary.BigEndian.Uint32(b[16:]))
	}
	return 0, 0
}

func (t *mp4Track) leaf(kind string, body *io.SectionReader) error {
	switch kind {
	case "stts", "stsz", "stsc", "stco", "co64":
		t.tables[kind] = body
		return nil
	case "tkhd", "hdlr", "mdhd", "stsd", "chap":
	default:
		return nil
	}
	b, err := readChunk(body, 4)
	if err != nil {
		return err
	}
	switch kind {
	case "tkhd":
		at := 12
		if b[0] == 1 {
			at = 20
		}
		if len(b) >= at+4 {
			t.id = binary.BigEndian.Uint32(b[at:])
		}
	case "hdlr":
		// QuickTime adds a second, data handler inside minf. Keep the first.
		if len(b) >= 12 && t.handler == "" {
			t.handler = string(b[8:12])
		}
	case "mdhd":
		t.scale, _ = timing(b)
	case "stsd":
		if len(b) < 16 {
			return ErrInvalidMedia
		}
		t.entry = string(b[12:16])
		if len(b) >= 44 {
			t.channels = int(binary.BigEndian.Uint16(b[32:]))
			t.rate = int(binary.BigEndian.Uint16(b[40:]))
		}
	case "chap":
		for ; len(b) >= 4 && len(t.chapters) < maxChapterTracks; b = b[4:] {
			t.chapters = append(t.chapters, binary.BigEndian.Uint32(b))
		}
	}
	return nil
}

// readAtoms reads iTunes tags and the cover from an ilst box.
func (m *mp4Reader) readAtoms(list *io.SectionReader) error {
	a := m.audio
	return m.eachBox(list, func(kind string, item *io.SectionReader) error {
		name := mp4Names[kind]
		return m.eachBox(item, func(part string, body *io.SectionReader) error {
			limit := int64(maxTagText + 8)
			if kind == "covr" {
				limit = maxCover
			}
			if body.Size() < 4 || body.Size() > limit {
				return nil
			}
			b, err := io.ReadAll(body)
			if err != nil {
				return err
			}
			switch {
			case part == "name" && kind == "----": // A free-form tag names itself.
				name = string(b[4:])
			case part != "data" || len(b) < 8:
			case kind == "covr":
				if len(a.cover) == 0 {
					a.cover = b[8:]
				}
			case name != "":
				a.setTag(name, atomText(kind, binary.BigEndian.Uint32(b), b[8:]))
			}
			return nil
		})
	})
}

func atomText(kind string, format uint32, b []byte) string {
	switch {
	case (kind == "trkn" || kind == "disk") && len(b) >= 6:
		number := strconv.Itoa(int(binary.BigEndian.Uint16(b[2:])))
		if total := binary.BigEndian.Uint16(b[4:]); total != 0 {
			number += "/" + strconv.Itoa(int(total))
		}
		return number
	case format == 1:
		return strings.ToValidUTF8(string(b), "")
	case format == 21 && len(b) > 0 && len(b) <= 8:
		var n uint64
		for _, digit := range b {
			n = n<<8 | uint64(digit)
		}
		return strconv.FormatUint(n, 10)
	}
	return ""
}

// neroChapters reads a chpl box: starts in 100 ns units and short titles.
func neroChapters(b []byte) []Chapter {
	at := 4
	if b[0] != 0 {
		at = 8
	}
	if len(b) <= at {
		return nil
	}
	var out []Chapter
	count := int(b[at])
	for b = b[at+1:]; count > 0 && len(b) >= 9; count-- {
		start, size := binary.BigEndian.Uint64(b), int(b[8])
		if len(b) < 9+size || start > uint64(1<<62)/100 {
			break
		}
		out = append(out, Chapter{Start: time.Duration(start * 100), Title: string(b[9 : 9+size])}) // #nosec G115 -- bounded above.
		b = b[9+size:]
	}
	return out
}
