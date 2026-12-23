package media

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"math"
	"strconv"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
)

const (
	waveformRate        = 16000
	waveformInterval    = 50
	waveformBucketBytes = waveformRate * waveformInterval / 1000 * 2
)

func (s *Service) waveform(ctx context.Context, id string, minuteMs int64) (apigen.TrackWaveform, error) {
	var result apigen.TrackWaveform
	if s.direct() {
		return result, errNoAnalysis
	}
	// Analysis must never occupy a playback or prewarm slot.
	select {
	case s.waveformSlots <- struct{}{}:
		defer func() { <-s.waveformSlots }()
	default:
		return result, errBusy
	}
	ctx, timeout := context.WithTimeout(ctx, 12*time.Second)
	defer timeout()
	source, err := s.tracks.OpenTrack(ctx, id)
	if err != nil {
		return result, err
	}
	defer func() { _ = source.File.Close() }()
	if !source.File.Unchanged() {
		return result, ErrChanged
	}
	input, err := transcodeInputFile(source.File)
	if err != nil {
		return result, err
	}

	result.StartMs = max(0, minuteMs-2000)
	result.IntervalMs = waveformInterval
	seconds := 64
	if minuteMs == 0 {
		seconds = 62
	}
	ctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)
	cmd := decodeCommand(ctx, s.ffmpeg, input, source.AudioStream, audioproc.DescriptorPath(),
		// Unlike playback, an incomplete waveform is not worth showing.
		[]string{"-xerror", "-ss", strconv.FormatInt(result.StartMs/1000, 10)},
		[]string{"-t", strconv.Itoa(seconds), "-filter_threads", "1", "-ac", "1", "-ar", strconv.Itoa(waveformRate), "-f", "s16le", "pipe:1"})
	out, err := cmd.StdoutPipe()
	if err != nil {
		return result, errTranscode
	}
	if err := cmd.Start(); err != nil {
		return result, errTranscode
	}
	done := make(chan struct{})
	go func() {
		defer close(done)
		watchTranscodeInput(ctx, source.File, cancel)
	}()
	levels, readErr := readLevels(out, seconds*1000/waveformInterval)
	if readErr != nil {
		cancel(readErr)
	}
	waitErr := cmd.Wait()
	cause := context.Cause(ctx)
	cancel(nil)
	<-done
	if errors.Is(cause, ErrChanged) || !source.File.Unchanged() {
		return result, ErrChanged
	}
	if readErr != nil || waitErr != nil || cause != nil {
		return result, errTranscode
	}
	result.Levels = levels
	return result, nil
}

// readLevels compresses the dynamic range with the square root of normalized
// RMS so that quieter passages remain visible. Keep a final partial interval.
func readLevels(r io.Reader, limit int) ([]int, error) {
	levels := make([]int, 0, limit)
	var buf [waveformBucketBytes]byte
	for {
		n, err := io.ReadFull(r, buf[:])
		if errors.Is(err, io.EOF) {
			return levels, nil
		}
		if (err != nil && !errors.Is(err, io.ErrUnexpectedEOF)) || n%2 != 0 || len(levels) == limit {
			return nil, errTranscode
		}
		var sum float64
		for i := 0; i < n; i += 2 {
			sample := float64(int16(binary.LittleEndian.Uint16(buf[i:i+2]))) / 32768 // #nosec G115 -- reinterpret the signed PCM bit pattern.
			sum += sample * sample
		}
		rms := math.Sqrt(sum / float64(n/2))
		levels = append(levels, int(math.Round(255*math.Sqrt(rms))))
		if n < len(buf) {
			return levels, nil
		}
	}
}
