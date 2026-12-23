package voiceclean

import (
	"math"
	"slices"
)

// Old tapes usually carry a faint steady tone under the voice, such as mains
// hum. When the tape's speed wavers, that tone shifts with it, so its phase
// shows how far ahead or behind the tape is at every moment. Without such a
// tone a waver can't be told from the voice's own melody, and the recording
// is left alone.

const (
	step      = Rate / curveRate // samples per point of the timing curve
	curveRate = 200

	minToneHz = 45
	maxToneHz = 400
	maxTones  = 5
	// A tone must stand this far above its surroundings nearly all the time.
	minToneDB = 3
	// Tones that belong to the tape waver together.
	minAgreement = 0.6
	// The waver must be this much stronger than noise could make it look. A
	// voice near the tone disturbs it more than noise does, and correcting a
	// steady tape would make the voice waver.
	minCertainty = 20
	// Slower changes than this many points are the recorder's own speed.
	drift = 3*curveRate + 1
	// A smaller waver, as a fraction of the tape's speed, is not audible.
	minWaver = 0.0015
)

// waverBands are the rates of wavering that are checked, in Hz. Correction
// covers the bands up to the first one lost in noise.
var waverBands = []float64{0.5, 1.5, 2.5, 4, 6}

// Warble describes how to measure and undo a tape's uneven speed.
type Warble struct {
	Tones []Tone `json:"tones"`
	// Cutoff is the fastest waver that is corrected, in Hz.
	Cutoff float64 `json:"cutoff"`
}

// Tone is a steady tone on the tape and its share in the measurement.
type Tone struct {
	Hz     float64 `json:"hz"`
	Weight float64 `json:"weight"`
}

// reading is what one tone says about each stretch of the recording: the
// timing curve, and how large an error noise puts into it.
type reading struct {
	hz            float64
	curves, noise [][]float64
	error         float64
}

func findWarble(stretches [][]float32) *Warble {
	var usable [][]float32
	for _, stretch := range stretches {
		if len(stretch) >= 8*Rate {
			usable = append(usable, stretch)
		}
	}
	var readings []reading
	for _, hz := range steadyTones(usable) {
		r := reading{hz: hz}
		for _, stretch := range usable {
			curve, noise := timing(stretch, hz)
			// The filters have no context at the ends.
			curve, noise = curve[curveRate:len(curve)-curveRate], noise[curveRate:len(noise)-curveRate]
			r.curves, r.noise = append(r.curves, curve), append(r.noise, noise)
		}
		r.error = bandPower(r.noise, 0.7, 5)
		if r.error > 0 {
			readings = append(readings, r)
		}
	}
	if len(readings) == 0 {
		return nil
	}
	slices.SortFunc(readings, func(a, b reading) int {
		if a.error < b.error {
			return -1
		}
		return 1
	})
	agreeing := readings[:1:1]
	total := 1 / readings[0].error
	for _, r := range readings[1:] {
		if agreement(readings[0].curves, r.curves) > minAgreement {
			agreeing = append(agreeing, r)
			total += 1 / r.error
		}
	}

	warble := &Warble{}
	combined := make([][]float64, len(usable))
	for i := range combined {
		combined[i] = make([]float64, len(agreeing[0].curves[i]))
	}
	for _, r := range agreeing {
		tone := Tone{Hz: r.hz, Weight: 1 / r.error / total}
		warble.Tones = append(warble.Tones, tone)
		for i, curve := range r.curves {
			for j, value := range curve {
				combined[i][j] += tone.Weight * value
			}
		}
	}
	for i := 1; i < len(waverBands); i++ {
		low, high := waverBands[i-1], waverBands[i]
		noise := 0.0
		for j, r := range agreeing {
			noise += warble.Tones[j].Weight * warble.Tones[j].Weight * bandPower(r.noise, low, high)
		}
		if bandPower(combined, low, high) < minCertainty*noise {
			break
		}
		warble.Cutoff = high
	}
	if warble.Cutoff == 0 || waver(combined, warble.Cutoff) < minWaver {
		return nil
	}
	return warble
}

// timing returns how many seconds the tape runs ahead at each point, measured
// from one tone, without drift slower than about three seconds. Noise moves a
// tone's phase and strength alike, but an uneven speed moves only its phase,
// so the second curve shows how much of the first may be noise.
func timing(audio []float32, hz float64) (curve, noise []float64) {
	points := (len(audio) + step - 1) / step
	curve, noise = make([]float64, points), make([]float64, points)
	width := max(8, 0.05*hz)
	filter := hann(int(Rate/width*1.6) | 1)
	half := len(filter) / 2
	turn := 2 * math.Pi * hz / Rate
	mixedRe, mixedIm := make([]float64, len(audio)), make([]float64, len(audio))
	for i, sample := range audio {
		sine, cosine := math.Sincos(turn * float64(i))
		mixedRe[i], mixedIm[i] = float64(sample)*cosine, -float64(sample)*sine
	}
	last, turns := 0.0, 0.0
	for p := range curve {
		var re, im float64
		first := p*step - half
		for k := max(0, -first); k < len(filter) && first+k < len(audio); k++ {
			re += filter[k] * mixedRe[first+k]
			im += filter[k] * mixedIm[first+k]
		}
		phase := math.Atan2(im, re)
		if p > 0 {
			turns -= 2 * math.Pi * math.Round((phase-last)/(2*math.Pi))
		}
		last = phase
		curve[p] = (phase + turns) / (2 * math.Pi * hz)
		noise[p] = math.Hypot(re, im)
	}
	slow := hann(drift)
	average := smooth(noise, slow)
	for p := range noise {
		noise[p] /= (average[p] + 1e-12) * 2 * math.Pi * hz
	}
	return subtract(curve, smooth(curve, slow)), subtract(noise, smooth(noise, slow))
}

// curve returns how many seconds the tape runs ahead at each point.
func (w *Warble) curve(audio []float32) []float64 {
	curve := make([]float64, (len(audio)+step-1)/step)
	for _, tone := range w.Tones {
		measured, _ := timing(audio, tone.Hz)
		for i, value := range measured {
			curve[i] += tone.Weight * value
		}
	}
	return smooth(curve, lowPass(w.Cutoff))
}

// correct plays audio back at an even speed. Its length stays the same.
func (w *Warble) correct(audio []float32) []float32 {
	curve := w.curve(audio)
	ahead := func(at float64) float64 {
		at = min(float64(len(curve)-1), max(0, at/step))
		first := min(int(at), len(curve)-1)
		second := min(first+1, len(curve)-1)
		mix := at - float64(first)
		return (curve[first]*(1-mix) + curve[second]*mix) * Rate
	}
	out := make([]float32, len(audio))
	for i := range out {
		at := float64(i)
		for range 3 {
			at = float64(i) - ahead(at)
		}
		out[i] = sampleBetween(audio, at)
	}
	return out
}

// waver is the typical speed error of the curves below cutoff.
func waver(curves [][]float64, cutoff float64) float64 {
	sum, count := 0.0, 0
	for _, curve := range curves {
		curve = smooth(curve, lowPass(cutoff))
		for i := 1; i < len(curve); i++ {
			speed := (curve[i] - curve[i-1]) * curveRate
			sum += speed * speed
			count++
		}
	}
	return math.Sqrt(sum / float64(max(1, count)))
}

// agreement is the correlation of two sets of curves in the slow range.
func agreement(a, b [][]float64) float64 {
	filter := lowPass(2.5)
	var ab, aa, bb float64
	for i := range a {
		x, y := smooth(a[i], filter), smooth(b[i], filter)
		for j := range x {
			ab += x[j] * y[j]
			aa += x[j] * x[j]
			bb += y[j] * y[j]
		}
	}
	return ab / math.Sqrt(aa*bb+1e-30)
}
