package media

import (
	"bytes"
	"context"
	"errors"
	"slices"
	"testing"
)

func TestWaveformLevels(t *testing.T) {
	pcm := make([]byte, waveformBucketBytes)
	pcm = append(pcm, bytes.Repeat([]byte{0, 32}, waveformBucketBytes/2)...)
	pcm = append(pcm, 0, 128, 255, 127)
	levels, err := readLevels(bytes.NewReader(pcm), 3)
	if err != nil || !slices.Equal(levels, []int{0, 128, 255}) {
		t.Fatalf("levels = %v, error %v", levels, err)
	}
	for _, invalid := range [][]byte{pcm, {1}} {
		if _, err := readLevels(bytes.NewReader(invalid), 2); !errors.Is(err, errTranscode) {
			t.Fatalf("invalid output accepted: %v", err)
		}
	}
}

func TestWaveformReservationAndCancellation(t *testing.T) {
	op := blockingOpener{make(chan string, 2)}
	s := New(op, "")
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	finished := make(chan error, 1)
	go func() { _, err := s.waveform(ctx, "first", 0); finished <- err }()
	<-op.started
	if len(s.slots) != 0 {
		t.Fatal("analysis occupied a live slot")
	}
	if _, err := s.waveform(ctx, "second", 0); !errors.Is(err, errBusy) {
		t.Fatalf("second request: %v", err)
	}
	cancel()
	if err := <-finished; !errors.Is(err, context.Canceled) || len(s.waveformSlots) != 0 {
		t.Fatalf("cancellation failed: %v", err)
	}
}
