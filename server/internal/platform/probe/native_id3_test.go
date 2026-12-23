package probe

import (
	"bytes"
	"context"
	"encoding/binary"
	"strings"
	"testing"
	"time"
)

// id3Tag builds a tag around frames, with a second of silent MP3 behind it.
func id3Tag(version, flags byte, frames ...[]byte) []byte {
	body := bytes.Join(frames, nil)
	n := len(body)
	head := []byte{'I', 'D', '3', version, 0, flags, byte(n >> 21 & 0x7f), byte(n >> 14 & 0x7f), byte(n >> 7 & 0x7f), byte(n & 0x7f)}
	silence := bytes.Repeat(append([]byte{0xff, 0xfb, 0x90, 0x64}, make([]byte, 413)...), 40)
	return bytes.Join([][]byte{head, body, silence}, nil)
}

func id3Text3(name, text string) []byte {
	return bytes.Join([][]byte{[]byte(name), be32(uint32(len(text) + 1)), {0, 0, 0}, []byte(text)}, nil)
}

func TestID3Tags(t *testing.T) {
	jpeg := append([]byte{0xff, 0xd8, 0xff, 0xe0}, bytes.Repeat([]byte{0xff, 0x00, 0x41}, 100)...)
	apic := append([]byte("\x00image/jpeg\x00\x03\x00"), jpeg...)
	picture := func(size []byte) []byte { return bytes.Join([][]byte{[]byte("APIC"), size, {0, 0}, apic}, nil) }
	unsynced := bytes.ReplaceAll(bytes.Join([][]byte{id3Text3("TIT2", "Hello"), picture(be32(uint32(len(apic))))}, nil),
		[]byte{0xff}, []byte{0xff, 0})
	v22 := bytes.Join([][]byte{[]byte("TT2"), {0, 0, 6}, []byte("\x00Hello"), []byte("PIC"), {0, byte((len(jpeg) + 6) >> 8), byte(len(jpeg) + 6)},
		[]byte("\x00JPG\x03\x00"), jpeg}, nil)
	for name, data := range map[string][]byte{
		"plain":                      id3Tag(3, 0, id3Text3("TIT2", "Hello"), picture(be32(uint32(len(apic))))),
		"unsynchronised, no padding": id3Tag(3, 0x80, unsynced),
		"iTunes sizes in v2.4":       id3Tag(4, 0, picture(be32(uint32(len(apic)))), id3Text3("TIT2", "Hello")),
		"v2.2":                       id3Tag(2, 0, v22),
		"extended header":            id3Tag(3, 0x40, be32(6), make([]byte, 6), id3Text3("TIT2", "Hello"), picture(be32(uint32(len(apic))))),
		"damage after the text":      id3Tag(3, 0, picture(be32(uint32(len(apic)))), id3Text3("TIT2", "Hello"), []byte("TALB\x7f\xff\xff\xff\x00\x00\x00x")),
	} {
		t.Run(name, func(t *testing.T) {
			file := writeInput(t, data)
			got, err := Native{}.ProbeFile(t.Context(), file)
			if err != nil || got.Tags.Title != "Hello" || !got.HasCover {
				t.Fatalf("got %+v, %v", got, err)
			}
			if cover := (Native{}).Cover(t.Context(), file); !bytes.Equal(cover, jpeg) {
				t.Fatalf("cover has %d bytes, want %d", len(cover), len(jpeg))
			}
		})
	}
}

func TestGenreNames(t *testing.T) {
	for text, want := range map[string]string{
		"17": "Rock", "(17)": "Rock", "(17)Loud": "Rock", "Rock": "Rock", "80s": "80s", "(live": "(live", "999": "999", "": "",
	} {
		if got := genreName(text); got != want {
			t.Errorf("%q = %q, want %q", text, got, want)
		}
	}
}

// Repeating a small thing many times must not take more than linear time.
func TestTagsReadInLinearTime(t *testing.T) {
	private := bytes.Join([][]byte{[]byte("PRIV"), be32(1), {0, 0, 'x'}}, nil)
	comment := func(text string) []byte {
		return append(binary.LittleEndian.AppendUint32(nil, uint32(len(text))), text...)
	}
	comments := bytes.Join([][]byte{comment("maker"), binary.LittleEndian.AppendUint32(nil, 1<<20), bytes.Repeat(comment("artist=aaaa"), 1<<20)}, nil)
	flac := bytes.Join([][]byte{[]byte("fLaC"), block(0, streamInfo()), block(0x84, comments)}, nil)
	for name, data := range map[string][]byte{
		"frames":   id3Tag(3, 0, id3Text3("TIT2", "Hello"), bytes.Repeat(private, 200_000)),
		"genres":   id3Tag(3, 0, id3Text3("TIT2", "Hello"), id3Text3("TCON", strings.Repeat("(1)", 5_000))),
		"comments": flac,
	} {
		t.Run(name, func(t *testing.T) {
			ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
			defer cancel()
			started := time.Now()
			if _, err := (Native{}).ProbeFile(ctx, writeInput(t, data)); err != nil {
				t.Fatal(err)
			}
			if took := time.Since(started); took > 3*time.Second {
				t.Fatalf("reading %d KiB took %v", len(data)>>10, took)
			}
		})
	}
}
