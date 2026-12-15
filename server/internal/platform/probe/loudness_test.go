package probe

import (
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

func TestReplayGainAttenuation(t *testing.T) {
	for tag, want := range map[string]float64{" -5.25 dB ": -5.25, "-3,5 dB": -3.5, "-900": -24, "+5.1 DB": 0} {
		got := (Prober{}).MusicGain(t.Context(), nil, Result{RawTags: map[string][]string{"REPLAYGAIN_TRACK_GAIN": {tag}}})
		if got == nil || *got != want {
			t.Fatalf("gain for %q = %v", tag, got)
		}
	}
	for _, tag := range []string{"NaN", "-Inf", "unknown", ""} {
		if (Prober{}).MusicGain(t.Context(), nil, Result{RawTags: map[string][]string{"ReplayGain Track Gain": {tag}}}) != nil {
			t.Fatal("accepted invalid tag")
		}
	}
	var tail summaryTail
	_, _ = tail.Write([]byte(strings.Repeat("x", 8192) + "Integrated loudness:\n I: -70.0 LUFS"))
	if tail.gain() != nil || len(tail) > 4096 {
		t.Fatal("expected bounded silent output")
	}
}

func TestIntegratedLoudness(t *testing.T) {
	ffmpeg, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg unavailable")
	}
	path := filepath.Join(t.TempDir(), "tone.wav")
	if err := exec.CommandContext(t.Context(), ffmpeg, "-f", "lavfi", "-i", "sine=frequency=1000:duration=2", "-af", "volume=4", path).Run(); err != nil {
		t.Fatal(err)
	}
	file, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = file.Close() }()
	p := Prober{FFmpeg: ffmpeg}
	gain := p.MusicGain(t.Context(), file, Result{})
	if gain == nil || math.Abs(*gain+9) > 1 {
		t.Fatalf("expected about -9 dB for a -9 LUFS tone, got %v", gain)
	}
}
