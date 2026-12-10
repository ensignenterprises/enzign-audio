package media

import (
	"context"
	"errors"
	"testing"
	"time"
)

// A write blocked below the HTTP layer can't update progress, so the
// watchdog must cancel the transcode on its own.
func TestTranscodeProgressWatchdogCancelsStalledOutput(t *testing.T) {
	ctx, cancel := context.WithCancelCause(t.Context())
	defer cancel(nil)
	output := &transcodeOutput{}
	output.progress.Store(time.Now().Add(-time.Hour).UnixNano())
	done := make(chan struct{})
	go func() {
		defer close(done)
		watchTranscodeProgress(ctx, output, 40*time.Millisecond, cancel)
	}()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("watchdog did not cancel a stalled transcode")
	}
	if !errors.Is(context.Cause(ctx), errStalled) {
		t.Fatalf("cause = %v, want %v", context.Cause(ctx), errStalled)
	}
}
