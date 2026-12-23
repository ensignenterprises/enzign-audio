// Package voiceclean makes old speech recordings easier to understand. It
// steadies slow tape warble, turns background noise down and evens out the
// volume. FFmpeg removes crackle while decoding, with DecodeFilter.
//
// A recording is cleaned in independent sections, so a listener can start
// anywhere. Every section gets the same Recipe and enough audio on both
// sides that neighboring sections meet without a seam.
package voiceclean

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"math"
	"os"
	"os/exec"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
)

const (
	// Rate is the sample rate of all audio in this package, in Hz. It covers
	// the range that carries speech, and old recordings hold little above it.
	Rate = 16000
	// Before is how many samples of context a section needs ahead of it.
	Before = Rate * 9 / 2
	// After is how many samples of context a section needs past its end.
	After = Rate * 4
	// MeasureFilter is the FFmpeg filter for audio passed to Analyze.
	MeasureFilter = "aformat=channel_layouts=mono"
	// DecodeFilter is the FFmpeg filter for audio passed to Clean. It repairs
	// clicks at the original sample rate, where they are shortest.
	DecodeFilter = MeasureFilter + ",adeclick=threshold=2"
	// Version changes whenever the same recording would sound different.
	Version = "2"

	// noiseLimit is how far noise is turned down at most, in dB.
	noiseLimit = "30"
	// caution keeps the denoiser from cutting into words. It matters more
	// for that than the limit does, which pauses profit from.
	caution = "0.5"
	// The denoiser settles and the volume is measured inside the context.
	settle = Rate * 3 / 2
	reach  = Rate * 5 / 4
)

var errDenoise = errors.New("voiceclean: the denoiser failed")

// Recipe is what one recording needs. It is worked out once from samples of
// the whole recording, so that every section is treated alike.
type Recipe struct {
	// Level is the typical volume of the voice, as a fraction of full scale.
	Level float64 `json:"level"`
	// Warble is nil unless the tape's speed can be measured and is uneven.
	Warble *Warble `json:"warble,omitempty"`
}

// Analyze works out the recipe from a few stretches of a recording.
func Analyze(stretches [][]float32) Recipe {
	return Recipe{Level: typicalLevel(stretches), Warble: findWarble(stretches)}
}

// Cleaner runs the denoiser program with its model.
type Cleaner struct{ denoiser, model string }

// New returns a cleaner for the voice-denoise program and a model file.
func New(denoiser, model string) *Cleaner { return &Cleaner{denoiser: denoiser, model: model} }

// Available reports whether the denoiser and its model are installed.
func (c *Cleaner) Available() bool {
	if c.denoiser == "" || c.model == "" {
		return false
	}
	if _, err := exec.LookPath(c.denoiser); err != nil {
		return false
	}
	info, err := os.Stat(c.model)
	return err == nil && info.Mode().IsRegular()
}

// Clean returns audio[from:to] cleaned. The rest of audio is context: up to
// Before samples ahead of from and After samples past to, or less where the
// recording starts or ends.
func (c *Cleaner) Clean(ctx context.Context, audio []float32, recipe Recipe, from, to int) ([]float32, error) {
	steady := audio
	if recipe.Warble != nil {
		steady = recipe.Warble.correct(audio)
	}
	start, end := max(0, from-settle), min(len(steady), to+reach)
	quiet, err := c.denoise(ctx, highPass(steady[start:end]))
	if err != nil {
		return nil, err
	}
	return level(quiet, recipe.Level)[from-start : to-start], nil
}

func (c *Cleaner) denoise(ctx context.Context, audio []float32) ([]float32, error) {
	input := make([]byte, 0, len(audio)*4)
	for _, sample := range audio {
		input = binary.NativeEndian.AppendUint32(input, math.Float32bits(sample))
	}
	cmd := audioproc.Command(ctx, c.denoiser, c.model, noiseLimit, caution)
	cmd.Stdin = bytes.NewReader(input)
	output, err := cmd.Output()
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	if err != nil {
		return nil, errDenoise
	}
	if len(output) != len(input) {
		return nil, errDenoise
	}
	clean := make([]float32, len(audio))
	for i := range clean {
		clean[i] = math.Float32frombits(binary.NativeEndian.Uint32(output[i*4:]))
		if !usable(clean[i]) {
			return nil, errDenoise
		}
	}
	return clean, nil
}

// Decoded reads FFmpeg's f32le output as exactly count samples. Audio that is
// missing or damaged becomes silence.
func Decoded(data []byte, count int) []float32 {
	samples := make([]float32, count)
	for i := range min(count, len(data)/4) {
		if sample := math.Float32frombits(binary.LittleEndian.Uint32(data[i*4:])); usable(sample) {
			samples[i] = sample
		}
	}
	return samples
}

// usable excludes invalid numbers and sizes far beyond full scale.
func usable(sample float32) bool { return sample > -100 && sample < 100 }
