package probe

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"testing"
	"time"
)

func writeInput(t *testing.T, data []byte) *os.File {
	t.Helper()
	path := filepath.Join(t.TempDir(), "input")
	if err := os.WriteFile(path, data, 0o600); err != nil {
		t.Fatal(err)
	}
	return openInput(t, path)
}

func be32(n uint32) []byte { return binary.BigEndian.AppendUint32(nil, n) }

func block(kind byte, body []byte) []byte {
	size := be32(uint32(len(body)))
	return append([]byte{kind, size[1], size[2], size[3]}, body...)
}

// streamInfo describes one second of 44.1 kHz stereo.
func streamInfo() []byte {
	info := make([]byte, 34)
	binary.BigEndian.PutUint64(info[10:], 44100<<44|1<<41|15<<36|44100)
	return info
}

// A size inside a tag must never decide how much memory to ask for.
func TestNativeIgnoresImpossibleTagSizes(t *testing.T) {
	huge := be32(0x7fffff00)
	picture := bytes.Join([][]byte{be32(3), be32(9), []byte("image/png"), be32(0), make([]byte, 16), huge}, nil)
	flac := bytes.Join([][]byte{[]byte("fLaC"), block(0, streamInfo()), block(0x86, picture)}, nil)
	comment := bytes.Join([][]byte{[]byte("fLaC"), block(0, streamInfo()), block(0x84, bytes.Repeat([]byte{0xff, 0xff, 0xff, 0x7f}, 4))}, nil)
	mp3 := bytes.Join([][]byte{
		{'I', 'D', '3', 4, 0, 0, 0, 0, 0, 40}, []byte("APIC"), {0x7f, 0x7f, 0x7f, 0x7f}, make([]byte, 32),
		bytes.Repeat(append([]byte{0xff, 0xfb, 0x90, 0x64}, make([]byte, 413)...), 400),
	}, nil)
	for name, data := range map[string][]byte{"flac picture": flac, "flac comment": comment, "id3 frame": mp3} {
		t.Run(name, func(t *testing.T) {
			file := writeInput(t, data)
			var before, after runtime.MemStats
			runtime.ReadMemStats(&before)
			got, err := Native{}.ProbeFile(t.Context(), file)
			runtime.ReadMemStats(&after)
			if err != nil || got.HasCover {
				t.Fatalf("got %+v, %v; want a file without a cover", got, err)
			}
			if used := after.TotalAlloc - before.TotalAlloc; used > 16<<20 {
				t.Fatalf("reading %d bytes took %d MiB", len(data), used>>20)
			}
		})
	}
}

func TestNativeStopsWhenCancelled(t *testing.T) {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	path := filepath.Join(t.TempDir(), "song.wav")
	if data, err := exec.CommandContext(t.Context(), "ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=duration=1", path).CombinedOutput(); err != nil {
		t.Fatalf("%v: %s", err, data)
	}
	wav, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Run("zeros after the audio", func(t *testing.T) {
		file := writeInput(t, append(wav, make([]byte, 64<<20)...))
		started := time.Now()
		got, err := Native{}.ProbeFile(t.Context(), file)
		if err != nil || got.Codec != "pcm_s16le" || time.Since(started) > 2*time.Second {
			t.Fatalf("got %+v, %v after %v", got, err, time.Since(started))
		}
	})
	t.Run("endless boxes", func(t *testing.T) {
		mp4 := append(append(be32(16), []byte("ftypisom\x00\x00\x00\x00")...), bytes.Repeat(append(be32(8), []byte("free")...), 8<<20)...)
		file := writeInput(t, mp4)
		ctx, cancel := context.WithTimeout(t.Context(), time.Millisecond)
		defer cancel()
		started := time.Now()
		_, err := Native{}.ProbeFile(ctx, file)
		if !errors.Is(err, context.DeadlineExceeded) && !errors.Is(err, ErrInvalidMedia) || time.Since(started) > 2*time.Second {
			t.Fatalf("got %v after %v", err, time.Since(started))
		}
	})
	t.Run("repeated chapter tracks", func(t *testing.T) {
		track := mp4Track{}
		if err := track.leaf("chap", io.NewSectionReader(bytes.NewReader(bytes.Repeat(be32(7), 200_000)), 0, 800_000)); err != nil || len(track.chapters) > maxChapterTracks {
			t.Fatalf("kept %d chapter tracks, %v", len(track.chapters), err)
		}
	})
}

// A long book saved as one fragment lists every sample in a single table.
func TestNativeReadsLongFragments(t *testing.T) {
	const samples = 200_000 // About 77 minutes of AAC at 44.1 kHz.
	box := func(kind string, parts ...[]byte) []byte {
		body := bytes.Join(parts, nil)
		return bytes.Join([][]byte{be32(uint32(len(body) + 8)), []byte(kind), body}, nil)
	}
	entry := make([]byte, 28)
	entry[17], entry[19] = 2, 16 // Two channels of 16 bits.
	binary.BigEndian.PutUint16(entry[24:], 44100)
	track := box("trak",
		box("tkhd", make([]byte, 12), be32(1), make([]byte, 68)),
		box("mdia", box("mdhd", make([]byte, 12), be32(44100), be32(0), make([]byte, 4)), box("hdlr", make([]byte, 8), []byte("soun"), make([]byte, 13)),
			box("minf", box("stbl", box("stsd", make([]byte, 4), be32(1), box("mp4a", entry))))))
	data := bytes.Join([][]byte{
		box("ftyp", []byte("isom"), be32(0)),
		box("moov", box("mvhd", make([]byte, 12), be32(1000), be32(0), make([]byte, 80)), track),
		box("moof", box("traf", box("tfhd", be32(0), be32(1)), box("tfdt", be32(0), be32(0)),
			box("trun", be32(0x300), be32(samples), bytes.Repeat(append(be32(1024), be32(300)...), samples)))),
	}, nil)
	got, err := Native{}.ProbeFile(t.Context(), writeInput(t, data))
	if want := samplesDuration(samples*1024, 44100); err != nil || got.Duration != want || got.Codec != "aac" {
		t.Fatalf("got %+v, %v; want %v", got, err, want)
	}
}

// Some taggers put a new tag in front of the old one. The first one counts.
func TestNativeReadsPastTwoID3Tags(t *testing.T) {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	dir := t.TempDir()
	make1 := func(name, title string) []byte {
		path := filepath.Join(dir, name)
		command := exec.CommandContext(t.Context(), "ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=duration=2",
			"-metadata", "title="+title, "-id3v2_version", "3", path)
		if data, err := command.CombinedOutput(); err != nil {
			t.Fatalf("%v: %s", err, data)
		}
		data, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		return data
	}
	tagged, other := make1("new.mp3", "New title"), make1("old.mp3", "Old title")
	size := 10 + (int(tagged[6])<<21 | int(tagged[7])<<14 | int(tagged[8])<<7 | int(tagged[9]))
	first := tagged[:size]
	// Pad the second tag past the window searched for the first frame.
	const padding = 200 << 10
	oldSize := int(other[6])<<21 | int(other[7])<<14 | int(other[8])<<7 | int(other[9])
	padded := oldSize + padding
	second := append([]byte{'I', 'D', '3', 3, 0, 0, byte(padded >> 21 & 0x7f), byte(padded >> 14 & 0x7f), byte(padded >> 7 & 0x7f), byte(padded & 0x7f)}, other[10:10+oldSize]...)
	second = append(second, make([]byte, padding)...)
	data := bytes.Join([][]byte{first, second, other[10+oldSize:]}, nil)
	got, err := Native{}.ProbeFile(t.Context(), writeInput(t, data))
	if err != nil || got.Tags.Title != "New title" || (got.Duration-2*time.Second).Abs() > 100*time.Millisecond {
		t.Fatalf("got %+v, %v", got, err)
	}
}
