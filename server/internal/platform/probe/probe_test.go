package probe

import (
	"context"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"time"
)

func TestProbeFixtures(t *testing.T) {
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is unavailable")
	}
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	dir := t.TempDir()
	generate := exec.CommandContext(t.Context(), "go", "run", ".", "-out", dir)
	generate.Dir = "../../../../tests/fixtures"
	if data, err := generate.CombinedOutput(); err != nil {
		t.Fatalf("generate fixtures: %v\n%s", err, data)
	}
	prober := Prober{Path: ffprobe}
	for _, format := range []struct {
		ext       string
		container string
		codec     string
	}{
		{"mp3", "mp3", "mp3"},
		{"flac", "flac", "flac"},
		{"m4a", "mp4", "aac"},
		{"ogg", "ogg", "opus"},
		{"wav", "wav", "pcm_s16le"},
	} {
		for _, prefix := range []string{"tagged", "untagged"} {
			name := prefix + "." + format.ext
			t.Run(name, func(t *testing.T) {
				got, err := prober.Probe(t.Context(), filepath.Join(dir, name))
				if err != nil {
					t.Fatal(err)
				}
				if !hasContainer(got.Container, format.container) || got.Codec != format.codec {
					t.Errorf("got %s / %s, want %s / %s", got.Container, got.Codec, format.container, format.codec)
				}
				if got.Duration < 1900*time.Millisecond || got.Duration > 2100*time.Millisecond ||
					got.Bitrate <= 0 || got.SampleRate != 48000 || got.Channels != 1 {
					t.Errorf("unexpected audio metadata: %+v", got)
				}
				wantTags := Tags{}
				if prefix == "tagged" {
					wantTags = Tags{
						Title: "Échos de 東京", Artist: "Fixture Artist", Album: "Fixture Album",
						AlbumArtist: "Fixture Ensemble", Track: 3, TrackTotal: 12, Disc: 2,
						DiscTotal: 4, Year: 2024, Genre: "Test Tone",
					}
					// RIFF INFO can hold the track string but has no album artist or disc tags.
					if format.ext == "wav" {
						wantTags.AlbumArtist = ""
						wantTags.Disc, wantTags.DiscTotal = 0, 0
					}
				}
				if got.Tags != wantTags {
					t.Errorf("tags got %+v, want %+v, raw: %v", got.Tags, wantTags, got.RawTags)
				}
				if wantCover := name == "tagged.mp3"; got.HasCover != wantCover {
					t.Errorf("cover got %t, want %t", got.HasCover, wantCover)
				}
			})
		}
	}

	t.Run("chapters.m4b", func(t *testing.T) {
		got, err := prober.Probe(t.Context(), filepath.Join(dir, "chapters.m4b"))
		if err != nil {
			t.Fatal(err)
		}
		if got.Codec != "aac" || !hasContainer(got.Container, "mp4") || got.Tags.Title != "Synthetic Story" {
			t.Errorf("unexpected audiobook metadata: %+v", got)
		}
		if len(got.Chapters) != 2 {
			t.Fatalf("chapters got %+v, want two", got.Chapters)
		}
		if ch := got.Chapters[0]; ch.Start != 0 || ch.End != 1500*time.Millisecond || ch.Title != "First Light" {
			t.Errorf("unexpected first chapter: %+v", ch)
		}
		if ch := got.Chapters[1]; ch.Start != 1500*time.Millisecond || ch.End != 3*time.Second || ch.Title != "夜明け" {
			t.Errorf("unexpected second chapter: %+v", ch)
		}
	})
	t.Run("truncated.m4a", func(t *testing.T) {
		path := filepath.Join(dir, "truncated.m4a")
		_, err := prober.Probe(t.Context(), path)
		if !errors.Is(err, ErrInvalidMedia) {
			t.Fatalf("got %v, want %v", err, ErrInvalidMedia)
		}
		if strings.Contains(err.Error(), path) {
			t.Error("corrupt-media error exposed the input path")
		}
	})
	t.Run("path fallback", func(t *testing.T) {
		path := filepath.Join(dir, "chapters.m4b")
		file, err := os.Open(path)
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = file.Close() }()
		got, err := prober.probeFile(t.Context(), file, "")
		if err != nil || got.Tags.Title != "Synthetic Story" || len(got.Chapters) != 2 {
			t.Fatalf("path probe result = %+v, %v", got, err)
		}
	})
	t.Run("opened file after replacement", func(t *testing.T) {
		if runtime.GOOS == "windows" {
			t.Skip("Windows prevents renaming the open fixture")
		}
		path := filepath.Join(dir, "chapters.m4b")
		file, err := os.Open(path)
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = file.Close() }()
		if err := os.Rename(path, filepath.Join(dir, "moved.m4b")); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte("replacement"), 0o600); err != nil {
			t.Fatal(err)
		}
		if _, err := prober.probeFile(t.Context(), file, ""); !errors.Is(err, errInputChanged) {
			t.Fatalf("path probe after replacement: %v", err)
		}
		if descriptorPath() != "" {
			got, err := prober.ProbeFile(t.Context(), file)
			if err != nil || got.Tags.Title != "Synthetic Story" || len(got.Chapters) != 2 {
				t.Fatalf("opened probe result = %+v, %v", got, err)
			}
		}
	})
}

func hasContainer(container, want string) bool {
	for name := range strings.SplitSeq(container, ",") {
		if name == want {
			return true
		}
	}
	return false
}

func TestProbeMissingExecutable(t *testing.T) {
	path := testInput(t)
	prober := Prober{Path: filepath.Join(t.TempDir(), "ffprobe")}
	if _, err := prober.Probe(t.Context(), path); !errors.Is(err, ErrFFprobeMissing) {
		t.Fatalf("got %v, want %v", err, ErrFFprobeMissing)
	}
}

func TestProbeCancellation(t *testing.T) {
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	if _, err := (Prober{}).Probe(ctx, testInput(t)); !errors.Is(err, context.Canceled) {
		t.Fatalf("got %v, want %v", err, context.Canceled)
	}
}

func TestProbeTimeout(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("requires a POSIX shell")
	}
	binary := filepath.Join(t.TempDir(), "slow-probe")
	if err := os.WriteFile(binary, []byte("#!/bin/sh\nexec sleep 10\n"), 0o700); err != nil {
		t.Fatal(err)
	}
	prober := Prober{Path: binary, Timeout: 100 * time.Millisecond}
	if _, err := prober.Probe(t.Context(), testInput(t)); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("got %v, want %v", err, context.DeadlineExceeded)
	}
}

func testInput(t *testing.T) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "fictional input")
	if err := os.WriteFile(path, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

// A wrapper that starts FFprobe without exec must not hold Probe past its
// deadline through the child's open stdout.
func TestProbeTimeoutKillsWrapperChildren(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("requires a POSIX shell")
	}
	binary := filepath.Join(t.TempDir(), "wrapper-probe")
	if err := os.WriteFile(binary, []byte("#!/bin/sh\nsleep 30\n"), 0o700); err != nil {
		t.Fatal(err)
	}
	prober := Prober{Path: binary, Timeout: 100 * time.Millisecond}
	start := time.Now()
	if _, err := prober.Probe(t.Context(), testInput(t)); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("got %v, want %v", err, context.DeadlineExceeded)
	}
	if elapsed := time.Since(start); elapsed > waitDelay+time.Second {
		t.Fatalf("probe returned after %v", elapsed)
	}
}

func TestProbeUnreadableFile(t *testing.T) {
	if runtime.GOOS == "windows" || os.Geteuid() == 0 {
		t.Skip("needs POSIX permissions and a non-root user")
	}
	path := testInput(t)
	if err := os.Chmod(path, 0); err != nil {
		t.Fatal(err)
	}
	_, err := (Prober{Path: "ffprobe-not-called"}).Probe(t.Context(), path)
	if !errors.Is(err, os.ErrPermission) {
		t.Fatalf("got %v, want a permission error", err)
	}
	if strings.Contains(err.Error(), path) {
		t.Fatalf("error leaks the path: %v", err)
	}
}

func TestProbeFailureToOpenInputIsNotInvalidMedia(t *testing.T) {
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is unavailable")
	}
	prober := Prober{Path: ffprobe}
	path := filepath.Join(t.TempDir(), "missing.mp3")
	// Exercise the error from FFprobe itself, after Go's input checks.
	_, err = prober.run(t.Context(), path, nil)
	if err == nil || errors.Is(err, ErrInvalidMedia) || strings.Contains(err.Error(), path) {
		t.Fatalf("FFprobe input-open error: %v", err)
	}
}
