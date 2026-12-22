package voiceclean

import (
	"math"
	"sync"
)

const (
	reachSamples = 16  // samples used on each side
	phases       = 512 // positions between two samples
)

// kernels holds a windowed sinc for every phase, plus one to blend toward.
var kernels = sync.OnceValue(func() *[phases + 1][2 * reachSamples]float32 {
	var table [phases + 1][2 * reachSamples]float32
	for phase := range table {
		part := float64(phase) / phases
		for k := range table[phase] {
			distance := part - float64(k+1-reachSamples)
			value := 1.0
			if distance != 0 {
				value = math.Sin(math.Pi*distance) / (math.Pi * distance)
			}
			window := 0.5 + 0.5*math.Cos(math.Pi*distance/(reachSamples+1))
			table[phase][k] = float32(value * window)
		}
	}
	return &table
})

// sampleBetween reads audio at a fractional position, as silence outside it.
func sampleBetween(audio []float32, at float64) float32 {
	whole := math.Floor(at)
	place := (at - whole) * phases
	phase := min(int(place), phases-1)
	mix := float32(place - float64(phase))
	table := kernels()
	near, next := &table[phase], &table[phase+1]
	first := int(whole) + 1 - reachSamples
	var sum float32
	for k := max(0, -first); k < len(near) && first+k < len(audio); k++ {
		sum += audio[first+k] * (near[k] + mix*(next[k]-near[k]))
	}
	return sum
}
