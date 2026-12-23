package voiceclean

import (
	"context"
	"encoding/binary"
	"math"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"testing"
)

// fakeDenoiser is a cleaner whose denoiser is a shell script.
func fakeDenoiser(t *testing.T, script string) *Cleaner {
	t.Helper()
	if runtime.GOOS == "windows" {
		t.Skip("needs a POSIX shell")
	}
	dir := t.TempDir()
	program, model := filepath.Join(dir, "denoise"), filepath.Join(dir, "model")
	if err := os.WriteFile(program, []byte("#!/bin/sh\n"+script+"\n"), 0o700); err != nil { //nolint:gosec // It must be executable.
		t.Fatal(err)
	}
	if err := os.WriteFile(model, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	return New(program, model)
}

func TestSectionsMeetWithoutASeam(t *testing.T) {
	audio := tape{hum: 0.01, noise: 0.003, waver: 0.012, seconds: 60}.record()
	cleaner := fakeDenoiser(t, "exec cat")
	recipe := Analyze(stretches(audio))
	if recipe.Warble == nil {
		t.Fatal("the test needs a recording with warble")
	}
	whole, err := cleaner.Clean(t.Context(), audio, recipe, 0, len(audio))
	if err != nil {
		t.Fatal(err)
	}
	if len(whole) != len(audio) {
		t.Fatalf("got %d samples, want %d", len(whole), len(audio))
	}
	const length = 10 * Rate
	for from := 0; from < len(audio); from += length {
		start, end := max(0, from-Before), min(len(audio), from+length+After)
		section, err := cleaner.Clean(t.Context(), audio[start:end], recipe, from-start, from+length-start)
		if err != nil {
			t.Fatal(err)
		}
		if len(section) != length {
			t.Fatalf("section at %d has %d samples", from, len(section))
		}
		for i, sample := range section {
			if off := math.Abs(float64(sample - whole[from+i])); off > 0.002 {
				t.Fatalf("section at %d s differs by %g after %d samples", from/Rate, off, i)
			}
		}
	}
}

func TestVolumeIsEvenedOutAndPausesStayQuiet(t *testing.T) {
	const second = Rate
	audio := make([]float32, 30*second)
	size := func(at int) float64 {
		switch {
		case at < 10*second:
			return 0.2
		case at < 20*second:
			return 0.03
		default:
			return 0.001 // a pause with a little noise
		}
	}
	for i := range audio {
		audio[i] = float32(size(i) * math.Sin(2*math.Pi*300/Rate*float64(i)))
	}
	out := level(audio, 0.08)
	loudness := func(from, to int) float64 {
		sum := 0.0
		for _, sample := range out[from*second : to*second] {
			if sample > 1 || sample < -1 {
				t.Fatalf("sample %g clips", sample)
			}
			sum += float64(sample) * float64(sample)
		}
		return math.Sqrt(sum / float64((to-from)*second))
	}
	loud, faint, pause := loudness(3, 7), loudness(13, 17), loudness(23, 27)
	if ratio := loud / faint; ratio < 0.7 || ratio > 1.8 {
		t.Errorf("loud speech is %g and faint speech %g, want them close", loud, faint)
	}
	if pause > faint/20 {
		t.Errorf("a pause at %g was turned up toward speech at %g", pause, faint)
	}
}

func TestLoudSyllablesKeepTheirShape(t *testing.T) {
	audio := make([]float32, 6*Rate)
	for i := range audio {
		size := 0.1
		if i/(Rate/10)%20 == 10 {
			size = 1.6 // a shout of 100 ms
		}
		audio[i] = float32(size * math.Sin(2*math.Pi*250/Rate*float64(i)))
	}
	out := duck(audio)
	for start := 0; start < len(out); start += frame {
		// A sine that is only turned down has a peak of √2 times its volume.
		// Bending or clipping it brings the two closer.
		peak, power := 0.0, 0.0
		for _, sample := range out[start : start+frame] {
			peak = max(peak, math.Abs(float64(sample)))
			power += float64(sample) * float64(sample) / frame
		}
		if peak > peakLevel+1e-6 {
			t.Fatalf("a sample of %g after %d ms is too loud", peak, start*1000/Rate)
		}
		if shape := peak / math.Sqrt(power); math.Abs(shape-math.Sqrt2) > 0.12 {
			t.Fatalf("the wave after %d ms has a peak of %g times its volume", start*1000/Rate, shape)
		}
	}
	if quiet := out[2*Rate]; quiet != audio[2*Rate] {
		t.Error("the volume away from a peak changed")
	}
}

func TestDamagedSamplesBecomeSilence(t *testing.T) {
	var data []byte
	for _, sample := range []float64{0.5, math.NaN(), math.Inf(1), 1e30, -0.25} {
		data = binary.LittleEndian.AppendUint32(data, math.Float32bits(float32(sample)))
	}
	got := Decoded(append(data, 1, 2), 7)
	if want := []float32{0.5, 0, 0, 0, -0.25, 0, 0}; !slices.Equal(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
	if got = Decoded(data, 1); !slices.Equal(got, []float32{0.5}) {
		t.Fatalf("got %v, want one sample", got)
	}
}

func TestDenoiserFailures(t *testing.T) {
	audio := make([]float32, Rate)
	for name, script := range map[string]string{
		"exit status":    "cat >/dev/null; exit 1",
		"missing output": "head -c 100",
		"invalid sample": `cat >/dev/null; head -c 64000 /dev/zero | tr '\000' '\377'`,
	} {
		t.Run(name, func(t *testing.T) {
			if _, err := fakeDenoiser(t, script).Clean(t.Context(), audio, Recipe{}, 0, len(audio)); err == nil {
				t.Fatal("bad output was accepted")
			}
		})
	}
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	if _, err := fakeDenoiser(t, "exec cat").Clean(ctx, audio, Recipe{}, 0, len(audio)); err == nil {
		t.Fatal("a cancelled section succeeded")
	}
}

func TestAvailableNeedsProgramAndModel(t *testing.T) {
	cleaner := fakeDenoiser(t, "exec cat")
	if !cleaner.Available() {
		t.Fatal("installed cleaner is unavailable")
	}
	for name, other := range map[string]*Cleaner{
		"nothing set": New("", ""),
		"no program":  New(filepath.Join(t.TempDir(), "missing"), cleaner.model),
		"no model":    New(cleaner.denoiser, filepath.Join(t.TempDir(), "missing")),
	} {
		if other.Available() {
			t.Errorf("%s: cleaner is available", name)
		}
	}
}
