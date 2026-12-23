package probe

import (
	"encoding/binary"
	"io"
	"slices"
)

// fragmentedLength reads the end of the last fragment of a sound track. The
// movie header of a fragmented file, as streaming tools write, has no length.
func (m *mp4Reader) fragmentedLength(sound *mp4Track) (samples uint64, ok bool) {
	if m.fragment == nil {
		return 0, false
	}
	err := m.eachBox(m.fragment, func(kind string, body *io.SectionReader) error {
		if kind != "traf" {
			return nil
		}
		part := fragment{sample: sound.sample}
		if err := m.eachBox(body, part.read); err != nil {
			return err
		}
		if part.track == sound.id && part.timed {
			samples, ok = part.start+part.length, true
		}
		return nil
	})
	return samples, ok && err == nil
}

// fragment is one track's share of a moof box.
type fragment struct {
	track         uint32
	sample        uint32 // The default duration of one sample.
	start, length uint64
	timed         bool
}

func (f *fragment) read(kind string, body *io.SectionReader) error {
	if !slices.Contains([]string{"tfhd", "tfdt", "trun"}, kind) {
		return nil
	}
	b, err := readChunk(body, 8)
	if err != nil {
		return err
	}
	flags := binary.BigEndian.Uint32(b) & 0xffffff
	switch kind {
	case "tfhd":
		f.track = binary.BigEndian.Uint32(b[4:])
		at := 8
		if flags&1 != 0 { // The base data offset.
			at += 8
		}
		if flags&2 != 0 { // The sample description.
			at += 4
		}
		if flags&8 != 0 && len(b) >= at+4 {
			f.sample = binary.BigEndian.Uint32(b[at:])
		}
	case "tfdt":
		f.start, f.timed = uint64(binary.BigEndian.Uint32(b[4:])), true
		if b[0] == 1 && len(b) >= 12 {
			f.start = binary.BigEndian.Uint64(b[4:])
		}
	case "trun":
		f.addRun(flags, uint64(binary.BigEndian.Uint32(b[4:])), b[8:])
	}
	return nil
}

func (f *fragment) addRun(flags uint32, count uint64, b []byte) {
	if flags&0x100 == 0 { // Every sample has the default duration.
		f.length += count * uint64(f.sample)
		return
	}
	for _, flag := range []uint32{1, 4} { // The data offset and first sample's flags.
		if flags&flag != 0 && len(b) >= 4 {
			b = b[4:]
		}
	}
	width := 0
	for _, flag := range []uint32{0x100, 0x200, 0x400, 0x800} {
		if flags&flag != 0 {
			width += 4
		}
	}
	for ; count > 0 && len(b) >= width; count-- {
		f.length += uint64(binary.BigEndian.Uint32(b))
		b = b[width:]
	}
}
