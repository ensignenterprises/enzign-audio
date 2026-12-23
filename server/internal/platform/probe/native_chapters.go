package probe

import (
	"context"
	"encoding/binary"
	"io"
	"strings"
	"unicode/utf16"
)

// maxChapters bounds the chapter list of one file.
const maxChapters = 4096

// textChapters reads a QuickTime chapter track: one text sample per chapter,
// lasting as long as its chapter.
func (t *mp4Track) textChapters(ctx context.Context, file *io.SectionReader) []Chapter {
	lengths := t.table("stts", 8)
	sizes := t.sampleSizes()
	offsets := t.sampleOffsets(sizes)
	var out []Chapter
	var elapsed uint64
	for _, run := range lengths {
		for range run[0] {
			i := len(out)
			if i >= len(offsets) || ctx.Err() != nil {
				return out
			}
			out = append(out, Chapter{
				Start: samplesDuration(elapsed, int(t.scale)),
				Title: sampleText(file, offsets[i], sizes[i]),
			})
			elapsed += uint64(run[1])
		}
	}
	return out
}

// table reads a counted sample table of 32-bit fields, width bytes per row.
func (t *mp4Track) table(kind string, width int) [][]uint32 {
	body := t.tables[kind]
	if body == nil {
		return nil
	}
	b, err := readChunk(io.NewSectionReader(body, 0, min(body.Size(), int64(8+maxChapters*width))), 8)
	if err != nil {
		return nil
	}
	count := int(min(binary.BigEndian.Uint32(b[4:]), maxChapters))
	var rows [][]uint32
	for b = b[8:]; len(b) >= width && len(rows) < count; b = b[width:] {
		row := make([]uint32, width/4)
		for i := range row {
			row[i] = binary.BigEndian.Uint32(b[4*i:])
		}
		rows = append(rows, row)
	}
	return rows
}

func (t *mp4Track) sampleSizes() []uint32 {
	body := t.tables["stsz"]
	if body == nil {
		return nil
	}
	b, err := readChunk(io.NewSectionReader(body, 0, min(body.Size(), 12+4*maxChapters)), 12)
	if err != nil {
		return nil
	}
	fixed, count := binary.BigEndian.Uint32(b[4:]), int(min(binary.BigEndian.Uint32(b[8:]), maxChapters))
	var sizes []uint32
	for b = b[12:]; len(sizes) < count; {
		size := fixed
		if fixed == 0 {
			if len(b) < 4 {
				break
			}
			size, b = binary.BigEndian.Uint32(b), b[4:]
		}
		sizes = append(sizes, size)
	}
	return sizes
}

// sampleOffsets lays the samples out in their chunks.
func (t *mp4Track) sampleOffsets(sizes []uint32) []int64 {
	var chunks []int64
	for _, row := range t.table("stco", 4) {
		chunks = append(chunks, int64(row[0]))
	}
	for _, row := range t.table("co64", 8) {
		chunks = append(chunks, int64(row[0])<<32|int64(row[1]))
	}
	runs := t.table("stsc", 12)
	var offsets []int64
	run := 0
	for i, at := range chunks {
		for run+1 < len(runs) && int64(runs[run+1][0]) <= int64(i+1) {
			run++
		}
		if len(runs) == 0 {
			return nil
		}
		for range runs[run][1] {
			if len(offsets) == len(sizes) {
				return offsets
			}
			offsets = append(offsets, at)
			at += int64(sizes[len(offsets)-1])
		}
	}
	return offsets
}

func sampleText(file *io.SectionReader, at int64, size uint32) string {
	if size < 2 || size > maxTagText {
		return ""
	}
	b := make([]byte, size)
	if _, err := file.ReadAt(b, at); err != nil {
		return ""
	}
	text := b[2:min(len(b), 2+int(binary.BigEndian.Uint16(b)))]
	if len(text) >= 2 && (text[0] == 0xfe && text[1] == 0xff || text[0] == 0xff && text[1] == 0xfe) {
		var order binary.ByteOrder = binary.BigEndian
		if text[0] == 0xff {
			order = binary.LittleEndian
		}
		var units []uint16
		for text = text[2:]; len(text) >= 2; text = text[2:] {
			units = append(units, order.Uint16(text))
		}
		return strings.TrimSpace(string(utf16.Decode(units)))
	}
	return strings.TrimSpace(strings.ToValidUTF8(string(text), ""))
}
