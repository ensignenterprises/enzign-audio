package probe

import (
	"bufio"
	"bytes"
	"context"
	"encoding/binary"
	"io"
)

// frame describes one MP3 or ADTS AAC frame header.
type frame struct {
	codec                         string
	size, samples, rate, channels int
	sideInfo                      int // MP3: bytes between the header and a Xing tag.
}

const (
	frameHeader = 6
	// syncWindow is how far junk before the first frame may run.
	syncWindow = 128 << 10
)

var (
	mp3Rates = [2][16]int{
		{0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320},
		{0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160},
	}
	mp3Samples = [3]int{44100, 48000, 32000}
	aacSamples = [13]int{96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350}
)

func parseFrame(b []byte) (frame, bool) {
	if len(b) < frameHeader || b[0] != 0xff || b[1]&0xe0 != 0xe0 {
		return frame{}, false
	}
	if b[1]&0xf6 == 0xf0 {
		return adtsFrame(b)
	}
	return mp3Frame(b)
}

func adtsFrame(b []byte) (frame, bool) {
	index := int(b[2] >> 2 & 0xf)
	size := int(b[3]&3)<<11 | int(b[4])<<3 | int(b[5]>>5)
	if index >= len(aacSamples) || size < 7 {
		return frame{}, false
	}
	channels := int(b[2]&1)<<2 | int(b[3]>>6)
	return frame{codec: "aac", size: size, samples: 1024, rate: aacSamples[index], channels: channels}, true
}

func mp3Frame(b []byte) (frame, bool) {
	version, layer := b[1]>>3&3, b[1]>>1&3
	bitrate, rate := int(b[2]>>4), int(b[2]>>2&3)
	if version == 1 || layer != 1 || bitrate == 0 || bitrate == 15 || rate == 3 {
		return frame{}, false
	}
	f := frame{codec: "mp3", samples: 1152, rate: mp3Samples[rate], channels: 2, sideInfo: 32}
	mono := b[3]>>6 == 3
	if mono {
		f.channels, f.sideInfo = 1, 17
	}
	table := 0
	if version != 3 { // MPEG-2 and 2.5 halve the frame, and halve or quarter the rate.
		table, f.samples, f.sideInfo = 1, 576, 17
		if mono {
			f.sideInfo = 9
		}
		f.rate /= 2
		if version == 0 {
			f.rate /= 2
		}
	}
	f.size = f.samples/8*mp3Rates[table][bitrate]*1000/f.rate + int(b[2]>>1&1)
	return f, true
}

func (f frame) sameStream(other frame) bool { return f.codec == other.codec && f.rate == other.rate }

// firstFrame finds the first header that another one of the same stream follows.
func firstFrame(r *io.SectionReader, start int64) (frame, int64, bool) {
	window := make([]byte, syncWindow)
	n, _ := r.ReadAt(window, start)
	window = window[:n]
	for i := 0; i+frameHeader <= len(window); i++ {
		f, ok := parseFrame(window[i:])
		if !ok {
			continue
		}
		next := make([]byte, frameHeader)
		if _, err := r.ReadAt(next, start+int64(i+f.size)); err != nil {
			continue
		}
		if following, ok := parseFrame(next); ok && f.sameStream(following) {
			return f, start + int64(i), true
		}
	}
	return frame{}, 0, false
}

func (a *nativeAudio) parseFrames(ctx context.Context, r *io.SectionReader, start int64) error {
	first, at, ok := firstFrame(r, start)
	if !ok {
		return ErrInvalidMedia
	}
	a.Container, a.Codec, a.SampleRate, a.Channels = first.codec, first.codec, first.rate, first.channels
	frames := taggedFrames(r, first, at)
	if frames == 0 {
		var err error
		if frames, err = countFrames(ctx, r, first, at); err != nil {
			return err
		}
	}
	a.Duration = samplesDuration(frames*uint64(first.samples), first.rate) // #nosec G115 -- 576, 1024 or 1152.
	a.setBitrate(r.Size() - at)
	_, _ = r.Seek(0, io.SeekStart)
	a.readTags(r)
	return nil
}

// taggedFrames reads the frame count from a Xing, Info or VBRI header.
func taggedFrames(r *io.SectionReader, first frame, at int64) uint64 {
	if first.codec != "mp3" {
		return 0
	}
	b := make([]byte, 64)
	n, _ := r.ReadAt(b, at)
	b = b[:n]
	if x := 4 + first.sideInfo; len(b) >= x+12 && (bytes.Equal(b[x:x+4], []byte("Xing")) || bytes.Equal(b[x:x+4], []byte("Info"))) {
		if b[x+7]&1 != 0 {
			return uint64(binary.BigEndian.Uint32(b[x+8:]))
		}
	}
	if len(b) >= 54 && bytes.Equal(b[36:40], []byte("VBRI")) {
		return uint64(binary.BigEndian.Uint32(b[50:]))
	}
	return 0
}

// countFrames walks every frame, since a variable bitrate file without a
// header gives no other exact length.
func countFrames(ctx context.Context, r *io.SectionReader, first frame, at int64) (uint64, error) {
	in := bufio.NewReaderSize(io.NewSectionReader(r, at, r.Size()-at), 64<<10)
	var frames uint64
	for junk := 0; junk < syncWindow; {
		if frames%4096 == 0 && ctx.Err() != nil {
			return 0, ctx.Err()
		}
		b, _ := in.Peek(frameHeader)
		if len(b) < frameHeader { // The end of the file.
			break
		}
		skip := 1
		if f, ok := parseFrame(b); ok && first.sameStream(f) {
			frames++
			skip, junk = f.size, 0
		} else {
			junk++
		}
		if n, _ := in.Discard(skip); n < skip {
			break
		}
	}
	return frames, nil
}
