//go:build linux

package media

import (
	"bytes"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

// unreadableFile fails like a bad disk sector when the server checks it.
type unreadableFile struct{ verifiedTestFile }

func (unreadableFile) Read([]byte) (int, error) { return 0, syscall.EIO }

// A few bad packets must not end a song early. A ruined file, or one the disk
// can't read to its end, must not pass for a complete track.
func TestDamagedSourceTranscodes(t *testing.T) {
	ffmpeg, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is unavailable")
	}
	filename := filepath.Join(t.TempDir(), "source.wma")
	generate := exec.CommandContext(t.Context(), ffmpeg, "-v", "error", "-f", "lavfi", "-i",
		"anoisesrc=duration=20:color=pink:seed=1", "-ac", "2", "-c:a", "wmav2", "-b:a", "128k", filename)
	if data, err := generate.CombinedOutput(); err != nil {
		t.Skipf("generate WMA audio: %v\n%s", err, data)
	}
	clean, err := os.ReadFile(filename)
	if err != nil {
		t.Fatal(err)
	}
	// The ASF data object holds the audio packets, after a 50-byte header.
	audio := bytes.Index(clean, []byte("\x36\x26\xb2\x75\x8e\x66\xcf\x11\xa6\xd9\x00\xaa\x00\x62\xce\x6c")) + 50
	if audio < 50 {
		t.Fatal("no ASF data object")
	}
	// Overwrites 16 bytes in every step.
	damage := func(step int) []byte {
		data, random := bytes.Clone(clean), rand.New(rand.NewPCG(1, 2)) //nolint:gosec // Repeatable damage.
		for i := audio + step/2; i < len(data); i++ {
			if (i-audio-step/2)%step < 16 {
				data[i] = byte(random.Uint32())
			}
		}
		return data
	}

	half := clean[:audio+(len(clean)-audio)/2]
	for _, test := range []struct {
		name       string
		data       []byte
		cataloged  time.Duration
		unreadable bool
		complete   bool
		seconds    float64
	}{
		{"clean", clean, 20 * time.Second, false, true, 19},
		{"glitches", damage((len(clean) - audio) / 40), 20 * time.Second, false, true, 19},
		{"ruined", damage(16), 20 * time.Second, false, false, 0},
		{"cataloged too long", clean, time.Hour, false, true, 19},
		{"length unknown", clean, 0, false, true, 19},
		{"cut short", half, 20 * time.Second, false, true, 9},
		{"read error", half, 20 * time.Second, true, false, 0},
	} {
		t.Run(test.name, func(t *testing.T) {
			if err := os.WriteFile(filename, test.data, 0o600); err != nil {
				t.Fatal(err)
			}
			input, err := os.Open(filename)
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = input.Close() }()
			file := verifyTestFile(t, input)
			source := Source{File: file, Duration: test.cataloged}
			if test.unreadable {
				source.File = unreadableFile{file}
			}
			w := httptest.NewRecorder()
			r := httptest.NewRequestWithContext(t.Context(), http.MethodGet, "/", nil)
			complete := func() (ok bool) {
				defer func() { _ = recover() }() // A broken stream panics with http.ErrAbortHandler.
				return New(nil, ffmpeg).transcode(w, r, source, cacheKey{}) == nil
			}()
			if complete != test.complete {
				t.Fatalf("transcode complete = %t, want %t", complete, test.complete)
			}
			if !complete {
				return
			}
			output := filepath.Join(t.TempDir(), "output.mp4")
			if err := os.WriteFile(output, w.Body.Bytes(), 0o600); err != nil {
				t.Fatal(err)
			}
			data, err := exec.CommandContext(t.Context(), ffprobe, "-v", "error", "-show_entries", "format=duration",
				"-of", "csv=p=0", output).Output()
			if err != nil {
				t.Fatal(err)
			}
			if seconds, err := strconv.ParseFloat(strings.TrimSpace(string(data)), 64); err != nil || seconds < test.seconds {
				t.Fatalf("transcode plays for %q s, want at least %v (%v)", data, test.seconds, err)
			}
		})
	}
}
