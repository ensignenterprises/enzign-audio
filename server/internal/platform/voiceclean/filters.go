package voiceclean

import (
	"math"
	"math/bits"
	"slices"
)

// hann is a bell-shaped averaging filter of odd length that sums to one.
func hann(length int) []float64 {
	filter := make([]float64, length)
	for i := range filter {
		filter[i] = (1 - math.Cos(2*math.Pi*float64(i+1)/float64(length+1))) / float64(length+1)
	}
	return filter
}

// lowPass keeps the part of a timing curve slower than cutoff Hz.
func lowPass(cutoff float64) []float64 {
	filter := hann(2*curveRate + 1)
	sum := 0.0
	for i := range filter {
		if x := 2 * cutoff / curveRate * float64(i-curveRate); x != 0 {
			filter[i] *= math.Sin(math.Pi*x) / (math.Pi * x)
		}
		sum += filter[i]
	}
	for i := range filter {
		filter[i] /= sum
	}
	return filter
}

// smooth applies an odd-length filter, holding the first and last values.
func smooth(values, filter []float64) []float64 {
	out := make([]float64, len(values))
	if len(values) == 0 {
		return out
	}
	half := len(filter) / 2
	held := make([]float64, 0, len(values)+2*half)
	held = append(held, slices.Repeat(values[:1], half)...)
	held = append(held, values...)
	held = append(held, slices.Repeat(values[len(values)-1:], half)...)
	for i := range out {
		sum := 0.0
		for k, value := range held[i : i+len(filter)] {
			sum += filter[k] * value
		}
		out[i] = sum
	}
	return out
}

func subtract(a, b []float64) []float64 {
	out := make([]float64, len(a))
	for i := range out {
		out[i] = a[i] - b[i]
	}
	return out
}

// bandPower is the mean power of the curves between two rates in Hz.
func bandPower(curves [][]float64, low, high float64) float64 {
	total := 0.0
	for _, curve := range curves {
		window := hann(len(curve) | 1)
		seconds := float64(len(curve)) / curveRate
		sum, count := 0.0, 0
		for bin := int(math.Ceil(low * seconds)); float64(bin) < high*seconds; bin++ {
			var re, im float64
			for i, value := range curve {
				sine, cosine := math.Sincos(2 * math.Pi * float64(bin) * float64(i) / float64(len(curve)))
				re += value * window[i] * cosine
				im += value * window[i] * sine
			}
			sum += re*re + im*im
			count++
		}
		total += sum / float64(max(1, count))
	}
	return total / float64(max(1, len(curves)))
}

// steadyTones finds narrow tones that are there nearly all the time, unlike
// the notes of a voice. The strongest comes first.
func steadyTones(stretches [][]float32) []float64 {
	const size, hop = 16384, 4096
	const first, last = minToneHz * size / Rate, maxToneHz * size / Rate
	window := hann(size | 1)
	strength := make([][]float64, last+1)
	for _, stretch := range stretches {
		for start := 0; start+size <= len(stretch); start += hop {
			block := make([]complex128, size)
			for i := range block {
				block[i] = complex(float64(stretch[start+i])*window[i], 0)
			}
			transform(block)
			total := make([]float64, 2*last+1)
			for i := 1; i < len(total); i++ {
				re, im := real(block[i-1]), imag(block[i-1])
				total[i] = total[i-1] + re*re + im*im
			}
			mean := func(from, to int) float64 {
				from = max(0, from)
				return (total[to+1] - total[from]) / float64(to+1-from)
			}
			for bin := first; bin <= last; bin++ {
				half := max(2, (bin+25)/50)
				around := max(mean(bin-4*half, bin-2*half), mean(bin+2*half, bin+4*half))
				strength[bin] = append(strength[bin], 10*math.Log10((mean(bin-half, bin+half)+1e-20)/(around+1e-20)))
			}
		}
	}
	type candidate struct{ hz, db float64 }
	var candidates []candidate
	for bin := first; bin <= last; bin++ {
		if values := strength[bin]; len(values) > 0 {
			slices.Sort(values)
			if db := values[len(values)*15/100]; db >= minToneDB {
				candidates = append(candidates, candidate{float64(bin) * Rate / size, db})
			}
		}
	}
	slices.SortStableFunc(candidates, func(a, b candidate) int {
		if a.db > b.db {
			return -1
		}
		if a.db < b.db {
			return 1
		}
		return 0
	})
	var tones []float64
	for _, c := range candidates {
		near := slices.ContainsFunc(tones, func(hz float64) bool { return math.Abs(hz-c.hz) <= 0.08*max(hz, c.hz) })
		if !near && len(tones) < maxTones {
			tones = append(tones, c.hz)
		}
	}
	return tones
}

// transform is an in-place fast Fourier transform. Its length must be a
// power of two.
func transform(values []complex128) {
	n := len(values)
	shift := 64 - bits.TrailingZeros(uint(n))
	for i := range values {
		if j := int(bits.Reverse64(uint64(i)) >> shift); j > i { // #nosec G115 -- both are below n.
			values[i], values[j] = values[j], values[i]
		}
	}
	for size := 2; size <= n; size *= 2 {
		sine, cosine := math.Sincos(-2 * math.Pi / float64(size))
		turn := complex(cosine, sine)
		for start := 0; start < n; start += size {
			factor := complex(1, 0)
			for k := start; k < start+size/2; k++ {
				odd := values[k+size/2] * factor
				values[k], values[k+size/2] = values[k]+odd, values[k]-odd
				factor *= turn
			}
		}
	}
}
