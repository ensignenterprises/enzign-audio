package voiceclean

import (
	"math"
	"testing"
)

func TestWarbleIsMeasuredFromHum(t *testing.T) {
	recording := tape{hum: 0.01, noise: 0.01, waver: 0.012, seconds: 60}
	audio := recording.record()
	warble := findWarble(stretches(audio))
	if warble == nil {
		t.Fatal("an audible waver was not found")
	}
	var before, after float64
	for point, measured := range warble.curve(audio) {
		if point < 3*curveRate || point > 57*curveRate {
			continue
		}
		actual := recording.ahead(float64(point) / curveRate)
		before += actual * actual
		after += (measured - actual) * (measured - actual)
	}
	if left := math.Sqrt(after / before); left > 0.25 {
		t.Fatalf("%.0f%% of the waver is left, want at most 25%%", left*100)
	}
}

func TestSpeedIsLeftAloneWithoutProofOfWarble(t *testing.T) {
	for name, recording := range map[string]tape{
		"steady tape with hum":       {hum: 0.01, noise: 0.01, seconds: 60},
		"steady tape, faint hum":     {hum: 0.003, noise: 0.02, seconds: 60},
		"steady tape, hiss and hum":  {hum: 0.001, noise: 0.005, seconds: 60},
		"wavering tape without hum":  {noise: 0.01, waver: 0.012, seconds: 60},
		"steady tape without hum":    {noise: 0.001, seconds: 60},
		"recording under 25 seconds": {hum: 0.01, waver: 0.012, seconds: 20},
	} {
		t.Run(name, func(t *testing.T) {
			if warble := findWarble(stretches(recording.record())); warble != nil {
				t.Fatalf("found a waver up to %g Hz", warble.Cutoff)
			}
		})
	}
}

func TestSilenceHasNoRecipe(t *testing.T) {
	recipe := Analyze([][]float32{make([]float32, 20*Rate)})
	if recipe.Warble != nil || recipe.Level != 0 {
		t.Fatalf("silence got %+v", recipe)
	}
	if recipe = Analyze(nil); recipe.Warble != nil || recipe.Level != 0 {
		t.Fatalf("an empty recording got %+v", recipe)
	}
}

func TestSampleBetweenFollowsTheWave(t *testing.T) {
	audio := make([]float32, 400)
	wave := func(at float64) float64 { return math.Sin(2 * math.Pi * 1000 / Rate * at) }
	for i := range audio {
		audio[i] = float32(wave(float64(i)))
	}
	for _, at := range []float64{100, 100.25, 200.5, 250.999} {
		if got := float64(sampleBetween(audio, at)); math.Abs(got-wave(at)) > 0.002 {
			t.Errorf("sample at %g is %g, want %g", at, got, wave(at))
		}
	}
}
