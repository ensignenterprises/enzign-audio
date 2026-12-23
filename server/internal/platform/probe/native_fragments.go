package probe

import (
	"bufio"
	"context"
	"encoding/binary"
	"io"
	"slices"
)

// fragmentedLength returns the end of the last fragment with the sound track,
// in the track's own time, or 0 without fragments. Streaming tools write such
// files. Another track can outlast the sound, so search from the end.
func (m *mp4Reader) fragmentedLength(sound *mp4Track) (samples uint64) {
	for _, moof := range slices.Backward(m.fragments) {
		err := m.eachBox(moof, func(kind string, body *io.SectionReader) error {
			if kind != "traf" {
				return nil
			}
			part := fragment{ctx: m.ctx, sample: sound.sample}
			if err := m.eachBox(body, part.read); err != nil {
				return err
			}
			if part.track == sound.id && part.timed {
				samples = max(samples, part.start+part.length)
			}
			return nil
		})
		if err != nil || samples > 0 {
			return samples
		}
	}
	return 0
}

// fragment is one track's share of a moof box.
type fragment struct {
	ctx           context.Context //nolint:containedctx // scoped to one file
	track         uint32
	sample        uint32 // The default duration of one sample.
	start, length uint64
	timed         bool
}

func (f *fragment) read(kind string, body *io.SectionReader) error {
	if !slices.Contains([]string{"tfhd", "tfdt", "trun"}, kind) {
		return nil
	}
	// A run lists every sample, which for a long book in one fragment is
	// megabytes. Read only the start here.
	b, err := readChunk(io.NewSectionReader(body, 0, min(body.Size(), 64)), 8)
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
		return f.addRun(flags, uint64(binary.BigEndian.Uint32(b[4:])), io.NewSectionReader(body, 8, body.Size()-8))
	}
	return nil
}

func (f *fragment) addRun(flags uint32, count uint64, body *io.SectionReader) error {
	if flags&0x100 == 0 { // Every sample has the default duration.
		f.length += count * uint64(f.sample)
		return nil
	}
	in := bufio.NewReaderSize(body, 64<<10)
	for _, flag := range []uint32{1, 4} { // The data offset and first sample's flags.
		if flags&flag != 0 {
			_, _ = in.Discard(4)
		}
	}
	width := 0
	for _, flag := range []uint32{0x100, 0x200, 0x400, 0x800} {
		if flags&flag != 0 {
			width += 4
		}
	}
	row := make([]byte, width)
	for i := range count {
		if i%4096 == 0 && f.ctx.Err() != nil {
			return f.ctx.Err()
		}
		if n, _ := io.ReadFull(in, row); n < width { // The end of a cut file.
			break
		}
		f.length += uint64(binary.BigEndian.Uint32(row))
	}
	return nil
}
