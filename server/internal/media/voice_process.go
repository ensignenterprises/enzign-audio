package media

import (
	"bytes"
	"context"
	"math"
	"strconv"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/voiceclean"
)

const (
	// Three stretches of this length stand for the whole recording.
	voiceStretch = 20 * voiceclean.Rate
	// FFmpeg reports where the last packet starts, so leave room for its end.
	voiceTail = voiceclean.Rate / 5
	// WAV sizes are 32-bit.
	maxVoiceSamples = (math.MaxUint32 - wavHeaderBytes) / 2
)

// measure finds a recording's exact length and what cleaning it needs.
func (v *voiceService) measure(ctx context.Context, recording *voiceRecording) (voiceDetails, error) {
	length, err := v.duration(ctx, recording)
	if err != nil {
		return voiceDetails{}, err
	}
	samples := int64(length.Seconds()*voiceclean.Rate) + voiceTail
	if samples > maxVoiceSamples {
		return voiceDetails{}, errVoice
	}
	var stretches [][]float32
	if samples <= 3*voiceStretch {
		audio, err := v.decode(ctx, recording, 0, int(samples), voiceclean.MeasureFilter)
		if err != nil {
			return voiceDetails{}, err
		}
		stretches = append(stretches, audio)
	} else {
		for part := range int64(3) {
			// Seconds, because FFmpeg seeks most precisely to round times.
			middle := samples * (2*part + 1) / 6 / voiceclean.Rate * voiceclean.Rate
			audio, err := v.decode(ctx, recording, middle-voiceStretch/2, voiceStretch, voiceclean.MeasureFilter)
			if err != nil {
				return voiceDetails{}, err
			}
			stretches = append(stretches, audio)
		}
	}
	return voiceDetails{Samples: samples, Recipe: voiceclean.Analyze(stretches)}, nil
}

// duration reads every packet, because some files only estimate their length.
func (v *voiceService) duration(ctx context.Context, recording *voiceRecording) (time.Duration, error) {
	source, input, err := v.openVerified(ctx, recording)
	if err != nil {
		return 0, err
	}
	defer func() { _ = source.File.Close() }()
	cmd := decodeCommand(ctx, v.ffmpeg, input, source.AudioStream, audioproc.DescriptorPath(), nil,
		[]string{"-c", "copy", "-progress", "pipe:1", "-f", "null", "-"})
	report, err := cmd.Output()
	if !source.File.Unchanged() {
		return 0, ErrChanged
	}
	if err != nil {
		return 0, errTranscode
	}
	length := int64(0)
	for line := range bytes.Lines(report) {
		if value, ok := bytes.CutPrefix(line, []byte("out_time_us=")); ok {
			if us, err := strconv.ParseInt(string(bytes.TrimSpace(value)), 10, 64); err == nil {
				length = max(length, us)
			}
		}
	}
	if length == 0 {
		return 0, errTranscode
	}
	return time.Duration(length) * time.Microsecond, nil
}

// decode returns count samples from a position through an FFmpeg filter, with
// silence past the end.
func (v *voiceService) decode(ctx context.Context, recording *voiceRecording, from int64, count int, filter string) ([]float32, error) {
	source, input, err := v.openVerified(ctx, recording)
	if err != nil {
		return nil, err
	}
	defer func() { _ = source.File.Close() }()
	seconds := func(samples int64) string {
		return strconv.FormatFloat(float64(samples)/voiceclean.Rate, 'f', 6, 64)
	}
	cmd := decodeCommand(ctx, v.ffmpeg, input, source.AudioStream, audioproc.DescriptorPath(),
		[]string{"-ss", seconds(from)},
		[]string{
			"-t", seconds(int64(count)), "-filter_threads", "1", "-af", filter,
			"-ac", "1", "-ar", strconv.Itoa(voiceclean.Rate), "-f", "f32le", "pipe:1",
		})
	data, err := cmd.Output()
	if !source.File.Unchanged() {
		return nil, ErrChanged
	}
	if err != nil {
		return nil, errTranscode
	}
	return voiceclean.Decoded(data, count), nil
}

// process cleans one section and returns it as 16-bit PCM.
func (v *voiceService) process(ctx context.Context, recording *voiceRecording, section int) ([]byte, error) {
	start := int64(section) * voiceSection
	end := min(recording.Samples, start+voiceSection)
	from, to := max(0, start-voiceclean.Before), min(recording.Samples, end+voiceclean.After)
	audio, err := v.decode(ctx, recording, from, int(to-from), voiceclean.DecodeFilter)
	if err != nil {
		return nil, err
	}
	clean, err := v.cleaner.Clean(ctx, audio, recording.Recipe, int(start-from), int(end-from))
	if err != nil {
		return nil, err
	}
	pcm := make([]byte, 0, len(clean)*2)
	for _, sample := range clean {
		value := int16(math.Round(float64(max(-1, min(1, sample))) * math.MaxInt16))
		pcm = append(pcm, byte(value), byte(value>>8)) // #nosec G115 -- the two halves of a sample.
	}
	return pcm, nil
}
