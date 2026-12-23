package probe

import (
	"context"
	"errors"
	"math/rand/v2"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// TestNativeMatchesFFprobe holds the reader inside the apps to what the
// server's FFprobe reports, so a file groups and plays the same in both.
func TestNativeMatchesFFprobe(t *testing.T) {
	dir := nativeFixtures(t)
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		name := entry.Name()
		if name == "truncated.m4a" || name == "longer-video.mp4" || strings.HasSuffix(name, ".txt") {
			continue
		}
		t.Run(name, func(t *testing.T) {
			path := filepath.Join(dir, name)
			want, err := Prober{}.Probe(t.Context(), path)
			if err != nil {
				t.Fatal(err)
			}
			got := probeNative(t, path)
			if got.Container != want.Container || got.Codec != want.Codec || got.SampleRate != want.SampleRate || got.Channels != want.Channels {
				t.Errorf("format got %s/%s %d Hz x%d, want %s/%s %d Hz x%d", got.Container, got.Codec, got.SampleRate, got.Channels,
					want.Container, want.Codec, want.SampleRate, want.Channels)
			}
			if off := (got.Duration - want.Duration).Abs(); off > 80*time.Millisecond {
				t.Errorf("duration got %v, want %v", got.Duration, want.Duration)
			}
			if got.Tags != want.Tags {
				t.Errorf("tags got %+v, want %+v, raw %v", got.Tags, want.Tags, got.RawTags)
			}
			if got.HasCover != want.HasCover {
				t.Errorf("cover got %t, want %t", got.HasCover, want.HasCover)
			}
			if len(got.Chapters) != len(want.Chapters) {
				t.Fatalf("chapters got %+v, want %+v", got.Chapters, want.Chapters)
			}
			for i, chapter := range got.Chapters {
				other := want.Chapters[i]
				if chapter.Title != other.Title || (chapter.Start-other.Start).Abs() > 10*time.Millisecond || (chapter.End-other.End).Abs() > 80*time.Millisecond {
					t.Errorf("chapter %d got %+v, want %+v", i, chapter, other)
				}
			}
		})
	}
	t.Run("sound shorter than the video", func(t *testing.T) {
		// FFprobe reports the longer track. A player needs the sound's length.
		if got := probeNative(t, filepath.Join(dir, "longer-video.mp4")); (got.Duration - 2*time.Second).Abs() > 80*time.Millisecond {
			t.Errorf("duration got %v, want 2s", got.Duration)
		}
	})
	t.Run("brand", func(t *testing.T) {
		if got := probeNative(t, filepath.Join(dir, "tagged.m4a")); len(got.RawTags["major_brand"]) != 1 || got.RawTags["major_brand"][0] != "M4A " {
			t.Errorf("major brand got %q", got.RawTags["major_brand"])
		}
	})
	t.Run("credits", func(t *testing.T) {
		for _, name := range []string{"credits.mp3", "credits.flac"} {
			got := probeNative(t, filepath.Join(dir, name))
			if tags := normalizedKeys(flatten(got.RawTags)); tags["narrator"] != "Fixture Voice" || tags["series"] != "Fixture Saga" {
				t.Errorf("%s credits got %v", name, got.RawTags)
			}
		}
	})
	t.Run("cover bytes", func(t *testing.T) {
		for _, name := range []string{"tagged.mp3", "cover.m4a", "cover.flac"} {
			file := openInput(t, filepath.Join(dir, name))
			if cover := (Native{}).Cover(t.Context(), file); !strings.HasPrefix(string(cover), "\x89PNG") {
				t.Errorf("%s cover starts %q", name, cover[:min(len(cover), 8)])
			}
		}
	})
	t.Run("unplayable", func(t *testing.T) {
		file := openInput(t, filepath.Join(dir, "alac.m4a"))
		prober := Native{Plays: func(r Result) bool { return r.Codec != "alac" }}
		if _, err := prober.ProbeFile(t.Context(), file); !errors.Is(err, ErrUnsupported) || !errors.Is(err, ErrInvalidMedia) {
			t.Errorf("got %v, want %v", err, ErrUnsupported)
		}
	})
	t.Run("damaged", func(t *testing.T) { testDamaged(t, dir, entries) })
}

// testDamaged cuts and corrupts every fixture. The reader may refuse a file
// or misread its tags, but it must return.
func testDamaged(t *testing.T, dir string, entries []os.DirEntry) {
	random := rand.New(rand.NewPCG(1, 2))
	path := filepath.Join(t.TempDir(), "damaged")
	for _, entry := range entries {
		data, err := os.ReadFile(filepath.Join(dir, entry.Name()))
		if err != nil {
			t.Fatal(err)
		}
		for round := range 60 {
			broken := append([]byte(nil), data...)
			if round%3 == 0 {
				broken = broken[:random.IntN(len(broken))]
			}
			// Aim at the headers, which are at either end of the file.
			for range 12 {
				if span := min(len(broken), 4096); span > 0 {
					at := random.IntN(span)
					if round%2 == 0 {
						at = len(broken) - 1 - at
					}
					broken[at] = byte(random.Uint32())
				}
			}
			if err := os.WriteFile(path, broken, 0o600); err != nil {
				t.Fatal(err)
			}
			ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
			_, err := Native{}.ProbeFile(ctx, openInput(t, path))
			cancel()
			if err != nil && !errors.Is(err, ErrInvalidMedia) {
				t.Fatalf("%s round %d: %v", entry.Name(), round, err)
			}
		}
	}
}

func TestNativeRefusesOtherFiles(t *testing.T) {
	for name, content := range map[string]string{
		"empty": "", "text": strings.Repeat("not audio at all ", 400), "short": "ID3", "tag only": "ID3\x04\x00\x00\x00\x00\x00\x00",
		"endless box": "\x00\x00\x00\x08ftyp\x00\x00\x00\x00moov",
	} {
		path := filepath.Join(t.TempDir(), "input")
		if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
			t.Fatal(err)
		}
		if _, err := (Native{}).ProbeFile(t.Context(), openInput(t, path)); !errors.Is(err, ErrInvalidMedia) {
			t.Errorf("%s: got %v, want %v", name, err, ErrInvalidMedia)
		}
	}
}

func nativeFixtures(t *testing.T) string {
	t.Helper()
	for _, tool := range []string{"ffmpeg", "ffprobe"} {
		if _, err := exec.LookPath(tool); err != nil {
			t.Skip(tool + " is unavailable")
		}
	}
	dir := t.TempDir()
	generate := exec.CommandContext(t.Context(), "go", "run", ".", "-out", dir)
	generate.Dir = "../../../../tests/fixtures"
	if data, err := generate.CombinedOutput(); err != nil {
		t.Fatalf("generate fixtures: %v\n%s", err, data)
	}
	tone := []string{"-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100:duration=3"}
	noise := []string{"-f", "lavfi", "-i", "anoisesrc=color=pink:sample_rate=44100:duration=3:seed=7", "-ac", "2"}
	picture := append(append([]string{}, tone...), "-f", "lavfi", "-i", "color=c=0x26647a:s=48x48:r=1:d=1", "-map", "0:a", "-map", "1:v",
		"-frames:v", "1", "-c:v", "png", "-disposition:v:0", "attached_pic")
	credits := []string{"-metadata", "title=Credits", "-metadata", "NARRATOR=Fixture Voice", "-metadata", "SERIES=Fixture Saga"}
	for name, args := range map[string][]string{
		"vbr-headerless.mp3": append(noise, "-c:a", "libmp3lame", "-q:a", "4", "-write_xing", "0", "-id3v2_version", "0"),
		"low-rate.mp3":       append(tone, "-ar", "22050", "-ac", "1", "-c:a", "libmp3lame", "-b:a", "48k", "-metadata", "title=Low"),
		"id3v23.mp3":         append(tone, "-c:a", "libmp3lame", "-id3v2_version", "3", "-metadata", "title=Ünïcode 音", "-metadata", "track=7"),
		"credits.mp3":        append(append(tone, "-c:a", "libmp3lame"), credits...),
		"credits.flac":       append(append(tone, "-c:a", "flac"), credits...),
		"utf16.mp3":          append(tone, "-c:a", "libmp3lame", "-id3v2_version", "3", "-metadata", "title=Ünïcode 音", "-metadata", "genre=(17)"),
		"numbered.mp3":       append(tone, "-c:a", "libmp3lame", "-id3v2_version", "4", "-metadata", "genre=101", "-metadata", "artist=Fixture"),
		"id3v1.mp3": append(tone, "-c:a", "libmp3lame", "-id3v2_version", "0", "-write_id3v1", "1", "-metadata", "title=Old tag",
			"-metadata", "artist=Fixture", "-metadata", "album=Tape", "-metadata", "track=4", "-metadata", "genre=Speech", "-metadata", "date=1999"),
		"dash.m4a":        append(noise, "-c:a", "aac", "-movflags", "+dash+frag_keyframe", "-metadata", "title=Fragments"),
		"part-length.m4a": append(noise, "-c:a", "aac", "-movflags", "+frag_keyframe", "-frag_duration", "500000"),
		"longer-video.mp4": {"-f", "lavfi", "-i", "sine=duration=2", "-f", "lavfi", "-i", "color=s=16x16:r=5:d=4", "-c:a", "aac", "-c:v", "mpeg4",
			"-movflags", "+frag_keyframe+empty_moov", "-g", "5"},
		"fragments.m4a": append(noise, "-c:a", "aac", "-movflags", "+frag_keyframe+empty_moov"),
		"stream.aac":    append(noise, "-c:a", "aac", "-f", "adts"),
		"alac.m4a":      append(noise, "-c:a", "alac", "-metadata", "title=Lossless", "-metadata", "track=2/9"),
		"vorbis.ogg":    append(noise, "-c:a", "libvorbis", "-metadata", "title=Vorbis", "-metadata", "artist=Fixture"),
		"tone.aiff":     append(tone, "-c:a", "pcm_s16be"),
		"tagged.aiff":   append(tone, "-c:a", "pcm_s16be", "-write_id3v2", "1", "-metadata", "title=Aiff", "-metadata", "artist=Fixture"),
		"deep.wav":      append(noise, "-c:a", "pcm_s24le"),
		"float.wav":     append(noise, "-c:a", "pcm_f32le"),
		"cover.m4a":     append(picture, "-c:a", "aac"),
		"cover.flac":    append(picture, "-c:a", "flac"),
	} {
		command := append(append([]string{"-nostdin", "-v", "error", "-y"}, args...), filepath.Join(dir, name))
		if data, err := exec.CommandContext(t.Context(), "ffmpeg", command...).CombinedOutput(); err != nil {
			t.Fatalf("generate %s: %v\n%s", name, err, data)
		}
	}
	return dir
}

func openInput(t *testing.T, path string) *os.File {
	t.Helper()
	file, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = file.Close() })
	return file
}

func probeNative(t *testing.T, path string) Result {
	t.Helper()
	got, err := Native{}.ProbeFile(t.Context(), openInput(t, path))
	if err != nil {
		t.Fatal(err)
	}
	return got
}

func flatten(raw map[string][]string) map[string]string {
	out := map[string]string{}
	for key, values := range raw {
		out[key] = values[0]
	}
	return out
}
