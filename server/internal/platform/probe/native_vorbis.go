package probe

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/binary"
	"io"
	"math"
	"strings"
)

const (
	maxFLACBlocks = 1024
	oggHeader     = 27
)

func (a *nativeAudio) parseFLAC(ctx context.Context, r *io.SectionReader) error {
	b := make([]byte, 42) // Magic, block header and STREAMINFO.
	if _, err := r.ReadAt(b, 0); err != nil || b[4]&0x7f != 0 {
		return ErrInvalidMedia
	}
	packed := binary.BigEndian.Uint64(b[18:])
	a.Container, a.Codec = "flac", "flac"
	a.SampleRate = int(packed >> 44)   // #nosec G115 -- 20 bits.
	a.Channels = int(packed>>41&7) + 1 // #nosec G115 -- 3 bits.
	a.Duration = samplesDuration(packed&(1<<36-1), a.SampleRate)
	a.setBitrate(r.Size())
	head := make([]byte, 4)
	at := int64(4)
	for range maxFLACBlocks {
		if err := ctx.Err(); err != nil {
			return err
		}
		if n, _ := r.ReadAt(head, at); n < len(head) {
			break
		}
		size := int64(head[1])<<16 | int64(head[2])<<8 | int64(head[3])
		if size > r.Size()-at-4 {
			break
		}
		body := io.NewSectionReader(r, at+4, size)
		switch head[0] & 0x7f {
		case 4:
			if comments, err := io.ReadAll(body); err == nil {
				a.readComments(comments)
			}
		case 6:
			if picture, err := io.ReadAll(body); err == nil {
				a.readPicture(picture)
			}
		}
		if head[0]&0x80 != 0 { // The last block before the audio.
			break
		}
		at += 4 + size
	}
	return nil
}

func (a *nativeAudio) parseOgg(ctx context.Context, r *io.SectionReader) error {
	b := make([]byte, oggHeader+255+64)
	n, _ := r.ReadAt(b, 0)
	b = b[:n]
	if len(b) < oggHeader || len(b) < oggHeader+int(b[26])+20 {
		return ErrInvalidMedia
	}
	serial := b[14:18]
	packet := b[oggHeader+int(b[26]):]
	a.Container = "ogg"
	clock, skip, comments := 48000, uint64(0), "OpusTags"
	switch {
	case bytes.HasPrefix(packet, []byte("\x01vorbis")):
		a.Codec, a.Channels = "vorbis", int(packet[11])
		a.SampleRate = int(binary.LittleEndian.Uint32(packet[12:]))
		clock, comments = a.SampleRate, "\x03vorbis"
	case bytes.HasPrefix(packet, []byte("OpusHead")):
		a.Codec, a.Channels, a.SampleRate = "opus", int(packet[9]), 48000
		skip = uint64(binary.LittleEndian.Uint16(packet[10:]))
	default:
		return ErrInvalidMedia
	}
	last, ok := lastOggPosition(r, serial)
	if !ok || last <= skip {
		return ErrInvalidMedia
	}
	a.Duration = samplesDuration(last-skip, clock)
	a.setBitrate(r.Size())
	second, err := secondOggPacket(ctx, r, serial)
	if err != nil {
		return err
	}
	if tags, ok := bytes.CutPrefix(second, []byte(comments)); ok {
		a.readComments(tags)
	}
	return nil
}

// lastOggPosition reads the stream's length from its last page. A page is
// under 64 KiB, so the end of the file holds at least one.
func lastOggPosition(r *io.SectionReader, serial []byte) (uint64, bool) {
	tail := make([]byte, min(r.Size(), 128<<10))
	if _, err := r.ReadAt(tail, r.Size()-int64(len(tail))); err != nil {
		return 0, false
	}
	for end := len(tail); ; {
		at := bytes.LastIndex(tail[:end], []byte("OggS"))
		if at < 0 {
			return 0, false
		}
		end = at
		if len(tail)-at < oggHeader || !bytes.Equal(tail[at+14:at+18], serial) {
			continue
		}
		if position := binary.LittleEndian.Uint64(tail[at+6:]); position != math.MaxUint64 {
			return position, true
		}
	}
}

// secondOggPacket joins the pages of the stream's comment packet. It returns
// nil when the packet is damaged or too large.
func secondOggPacket(ctx context.Context, r *io.SectionReader, serial []byte) ([]byte, error) {
	var packet []byte
	packets := 0
	page := make([]byte, oggHeader+255)
	for at := int64(0); at < 2*maxTag; {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		n, _ := r.ReadAt(page, at)
		if n < oggHeader || string(page[:4]) != "OggS" || n < oggHeader+int(page[26]) {
			return nil, nil
		}
		lacing := page[oggHeader : oggHeader+int(page[26])]
		at += oggHeader + int64(len(lacing))
		ours := bytes.Equal(page[14:18], serial)
		for _, size := range lacing {
			if ours && packets == 1 {
				part := make([]byte, size)
				if n, _ := r.ReadAt(part, at); n < len(part) || len(packet) > maxTag {
					return nil, nil
				}
				packet = append(packet, part...)
			}
			at += int64(size)
			if ours && size < 255 {
				if packets++; packets == 2 {
					return packet, nil
				}
			}
		}
	}
	return nil, nil
}

// field cuts a value with a 32-bit length in front from b.
func field(b []byte, order binary.ByteOrder) (value, rest []byte, ok bool) {
	if len(b) < 4 || int64(order.Uint32(b)) > int64(len(b)-4) {
		return nil, nil, false
	}
	size := int(order.Uint32(b))
	return b[4 : 4+size], b[4+size:], true
}

// readComments adds Vorbis comments, which FLAC and Opus use too. FFprobe
// joins repeated names with a semicolon.
func (a *nativeAudio) readComments(b []byte) {
	_, b, ok := field(b, binary.LittleEndian) // The encoder's name.
	if !ok || len(b) < 4 {
		return
	}
	count := binary.LittleEndian.Uint32(b)
	b = b[4:]
	for ; count > 0; count-- {
		var comment []byte
		if comment, b, ok = field(b, binary.LittleEndian); !ok {
			return
		}
		key, content, _ := bytes.Cut(comment, []byte("="))
		if len(a.cover) == 0 && bytes.EqualFold(key, []byte("metadata_block_picture")) {
			if picture, err := base64.StdEncoding.AppendDecode(nil, content); err == nil {
				a.readPicture(picture)
			}
			continue
		}
		if len(key) > maxTagText || len(content) > maxTagText {
			continue
		}
		name, value := strings.ToLower(string(key)), string(content)
		// Compare first, so many repeats don't copy an ever longer value.
		if earlier := a.tags[name]; earlier != "" && len(earlier)+len(value) < maxTagText {
			value = earlier + ";" + value
		} else if earlier != "" {
			continue
		}
		a.setTag(name, value)
	}
}

// readPicture keeps the first picture of a FLAC picture block.
func (a *nativeAudio) readPicture(b []byte) {
	if len(a.cover) > 0 || len(b) < 4 {
		return
	}
	_, b, ok := field(b[4:], binary.BigEndian) // Its media type, after the picture's kind.
	if !ok {
		return
	}
	if _, b, ok = field(b, binary.BigEndian); !ok || len(b) < 16 { // Its description.
		return
	}
	if picture, _, ok := field(b[16:], binary.BigEndian); ok { // After its dimensions.
		a.cover = picture
	}
}
