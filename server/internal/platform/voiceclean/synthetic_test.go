package voiceclean

import (
	"math"
	"math/rand/v2"
)

// tape describes a synthetic recording: a voice-like sound on a tape.
type tape struct {
	hum, noise, waver float64
	seconds           int
}

const waverHz = 0.7

// ahead is how many seconds the synthetic tape runs ahead at a time.
func (t tape) ahead(at float64) float64 {
	return t.waver / (2 * math.Pi * waverHz) * math.Sin(2*math.Pi*waverHz*at)
}

func (t tape) record() []float32 {
	random := rand.New(rand.NewPCG(7, 9)) //nolint:gosec // Repeatable audio.
	audio := make([]float32, t.seconds*Rate)
	for i := range audio {
		at := float64(i) / Rate
		at += t.ahead(at)
		sample := voice(at)
		for harmonic, size := range []float64{1, 0.4, 0.5} {
			sample += t.hum * size * math.Sin(2*math.Pi*60*float64(harmonic+1)*at)
		}
		audio[i] = float32(sample + t.noise*random.NormFloat64())
	}
	return audio
}

// voice has a wandering pitch, syllables and pauses, like speech.
func voice(at float64) float64 {
	syllable := max(0, math.Sin(2*math.Pi*1.9*at)) * max(0, math.Sin(2*math.Pi*0.23*at)+0.6)
	melody := 2 * math.Pi * (130*at + 9*math.Sin(1.3*at) + 5*math.Sin(2.9*at+1))
	sample := 0.0
	for harmonic := 1; harmonic <= 12; harmonic++ {
		sample += math.Sin(float64(harmonic)*melody) / float64(harmonic)
	}
	return 0.06 * syllable * sample
}

func stretches(audio []float32) [][]float32 {
	third := len(audio) / 3
	return [][]float32{audio[:third], audio[third : 2*third], audio[2*third:]}
}
