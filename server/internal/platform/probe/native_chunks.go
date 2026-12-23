package probe

import (
	"context"
	"encoding/binary"
	"io"
	"math"
	"strconv"
)

const (
	// maxHeader bounds the format and tag chunks read into memory.
	maxHeader = 1 << 20
	// maxChunks stops at a tail of zeros, which would read as endless chunks.
	maxChunks = 4096
)

// eachChunk visits the chunks of a RIFF or AIFF file.
func eachChunk(ctx context.Context, r *io.SectionReader, order binary.ByteOrder, visit func(id string, body *io.SectionReader) error) error {
	head := make([]byte, 8)
	at := int64(12)
	for seen := 0; at+8 <= r.Size() && seen < maxChunks; seen++ {
		if err := ctx.Err(); err != nil {
			return err
		}
		if _, err := r.ReadAt(head, at); err != nil {
			return err
		}
		size := int64(order.Uint32(head[4:]))
		// A recorder that crashed leaves the last size unset. Read what is there.
		body := io.NewSectionReader(r, at+8, min(size, r.Size()-at-8))
		if err := visit(string(head[:4]), body); err != nil {
			return err
		}
		at += 8 + size + size&1
	}
	return nil
}

func readChunk(body *io.SectionReader, least int) ([]byte, error) {
	if body.Size() < int64(least) || body.Size() > maxHeader {
		return nil, ErrInvalidMedia
	}
	return io.ReadAll(body)
}

var riffNames = map[string]string{
	"INAM": "title", "IART": "artist", "IPRD": "album", "ICRD": "date", "IGNR": "genre", "IPRT": "track", "ITRK": "track",
}

func (a *nativeAudio) parseWAV(ctx context.Context, r *io.SectionReader) error {
	var perSecond, data int64
	err := eachChunk(ctx, r, binary.LittleEndian, func(id string, body *io.SectionReader) error {
		switch id {
		case "fmt ":
			b, err := readChunk(body, 16)
			if err != nil {
				return err
			}
			format, bits := binary.LittleEndian.Uint16(b), int(binary.LittleEndian.Uint16(b[14:]))
			if format == 0xfffe && len(b) >= 26 { // Extensible: the real format follows.
				format = binary.LittleEndian.Uint16(b[24:])
			}
			a.Codec = pcmCodec(format == 3, bits, "le")
			if format != 1 && format != 3 {
				a.Codec = ""
			}
			a.Channels = int(binary.LittleEndian.Uint16(b[2:]))
			a.SampleRate = int(binary.LittleEndian.Uint32(b[4:]))
			perSecond = int64(binary.LittleEndian.Uint32(b[8:]))
		case "data":
			data = body.Size()
		case "LIST":
			a.readInfo(body)
		case "id3 ", "ID3 ":
			a.readID3(body)
		}
		return nil
	})
	if err != nil || perSecond <= 0 {
		return ErrInvalidMedia
	}
	a.Container = "wav"
	a.Duration = samplesDuration(uint64(data), int(perSecond)) // #nosec G115 -- a chunk size is not negative.
	a.Bitrate = perSecond * 8
	return nil
}

func (a *nativeAudio) readInfo(body *io.SectionReader) {
	b, err := readChunk(body, 4)
	if err != nil || string(b[:4]) != "INFO" {
		return
	}
	for b = b[4:]; len(b) >= 8; {
		name, size := riffNames[string(b[:4])], int(binary.LittleEndian.Uint32(b[4:]))
		b = b[8:]
		if size < 0 || size > len(b) {
			return
		}
		if name != "" {
			a.setTag(name, string(b[:size]))
		}
		b = b[min(len(b), size+size&1):]
	}
}

func (a *nativeAudio) parseAIFF(ctx context.Context, r *io.SectionReader) error {
	err := eachChunk(ctx, r, binary.BigEndian, func(id string, body *io.SectionReader) error {
		switch id {
		case "COMM":
			b, err := readChunk(body, 18)
			if err != nil {
				return err
			}
			a.Channels = int(binary.BigEndian.Uint16(b))
			a.SampleRate = int(extended(b[8:18]))
			order := "be"
			if len(b) >= 22 && string(b[18:22]) != "NONE" { // AIFF-C names its encoding.
				if order = ""; string(b[18:22]) == "sowt" {
					order = "le"
				}
			}
			if order != "" {
				a.Codec = pcmCodec(false, int(binary.BigEndian.Uint16(b[6:])), order)
			}
			a.Duration = samplesDuration(uint64(binary.BigEndian.Uint32(b[2:])), a.SampleRate)
		case "NAME":
			if b, err := readChunk(body, 1); err == nil {
				a.setTag("title", string(b))
			}
		case "ID3 ", "id3 ":
			a.readID3(body)
		}
		return nil
	})
	if err != nil {
		return ErrInvalidMedia
	}
	a.Container = "aiff"
	a.setBitrate(r.Size())
	return nil
}

// extended reads the 80-bit float AIFF uses for its sample rate.
func extended(b []byte) float64 {
	exponent := int(binary.BigEndian.Uint16(b)&0x7fff) - 16383 - 63
	return math.Ldexp(float64(binary.BigEndian.Uint64(b[2:])), exponent)
}

func pcmCodec(float bool, bits int, order string) string {
	switch {
	case bits == 8 && order == "le":
		return "pcm_u8"
	case bits == 8:
		return "pcm_s8"
	case float && (bits == 32 || bits == 64):
		return "pcm_f" + strconv.Itoa(bits) + order
	case !float && (bits == 16 || bits == 24 || bits == 32):
		return "pcm_s" + strconv.Itoa(bits) + order
	}
	return ""
}
