package voiceclean

import (
	"math"
	"slices"
)

const (
	frame = Rate / 50 // 20 ms

	targetLevel = 0.1  // -20 dBFS while someone speaks
	maxGain     = 10.0 // +20 dB
	minGain     = 0.5
	// Sound this far below the voice is a pause, so it is not turned up.
	pauseLevel = 0.1
	// typicalWeight pulls the measured volume toward the recording's own.
	typicalWeight = 0.15
	softLimit     = 0.7
)

// highPass removes rumble and hum below the voice.
func highPass(audio []float32) []float32 {
	const cutoff = 80.0
	turn := 2 * math.Pi * cutoff / Rate
	alpha := math.Sin(turn) / math.Sqrt2
	a0 := 1 + alpha
	b0, b1 := (1+math.Cos(turn))/2/a0, -(1+math.Cos(turn))/a0
	a1, a2 := -2*math.Cos(turn)/a0, (1-alpha)/a0
	out := make([]float32, len(audio))
	var x1, x2, y1, y2 float64
	for i, sample := range audio {
		x := float64(sample)
		y := b0*x + b1*x1 + b0*x2 - a1*y1 - a2*y2
		x1, x2, y1, y2 = x, x1, y, y1
		out[i] = float32(y)
	}
	return out
}

// framePower returns the mean square of each 20 ms.
func framePower(audio []float32) []float64 {
	power := make([]float64, (len(audio)+frame-1)/frame)
	for i, sample := range audio {
		power[i/frame] += float64(sample) * float64(sample) / frame
	}
	return power
}

// typicalLevel is loud enough that pauses and noise don't count, and not so
// loud that one bang does.
func typicalLevel(stretches [][]float32) float64 {
	var power []float64
	for _, stretch := range stretches {
		power = append(power, framePower(highPass(stretch))...)
	}
	if len(power) == 0 {
		return 0
	}
	slices.Sort(power)
	return math.Sqrt(power[len(power)*85/100])
}

// level evens out the volume over about two seconds, leaving pauses quiet.
func level(audio []float32, typical float64) []float32 {
	if typical <= 0 {
		return audio
	}
	power := framePower(audio)
	const radius = reach / frame
	gains := make([]float64, len(power))
	for i := range gains {
		sum, weights := 0.0, 0.0
		for j := -radius; j <= radius; j++ {
			weight := 0.5 + 0.5*math.Cos(math.Pi*float64(j)/(radius+1))
			sum += typicalWeight * weight * typical * typical
			weights += typicalWeight * weight
			if at := i + j; at >= 0 && at < len(power) && power[at] > typical*typical*pauseLevel*pauseLevel {
				sum += weight * power[at]
				weights += weight
			}
		}
		gains[i] = min(maxGain, max(minGain, targetLevel/math.Sqrt(sum/weights)))
	}
	out := make([]float32, len(audio))
	for i, sample := range audio {
		// Gains belong to the middle of their frame.
		at := (float64(i)+0.5)/frame - 0.5
		first := min(len(gains)-1, max(0, int(math.Floor(at))))
		second := min(len(gains)-1, first+1)
		mix := min(1, max(0, at-float64(first)))
		out[i] = limit(float64(sample) * (gains[first]*(1-mix) + gains[second]*mix))
	}
	return out
}

// limit rounds off peaks that would otherwise clip.
func limit(sample float64) float32 {
	if size := math.Abs(sample); size > softLimit {
		size = softLimit + (1-softLimit)*math.Tanh((size-softLimit)/(1-softLimit))
		return float32(math.Copysign(size, sample))
	}
	return float32(sample)
}
