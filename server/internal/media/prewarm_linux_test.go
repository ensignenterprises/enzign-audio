package media

import (
	"context"
	"os/exec"
	"testing"
	"time"
)

type stalledWriter struct{ entered, release chan struct{} }

func (w stalledWriter) Write(p []byte) (int, error) {
	close(w.entered)
	<-w.release
	return len(p), nil
}

func TestLiveReclaimsSlotDespiteBlockedCache(t *testing.T) {
	s := New(nil, "")
	s.ConfigureCache(t.Context(), t.TempDir(), 100)
	s.slots <- struct{}{}
	w := stalledWriter{make(chan struct{}), make(chan struct{})}
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	s.cache.interrupt = cancel
	finished := make(chan error, 1)
	go func() {
		finished <- s.runPreparation(exec.CommandContext(ctx, "sh", "-c", "printf audio; exec sleep 30"), w)
	}()
	select {
	case <-w.entered:
	case <-time.After(5 * time.Second):
		t.Fatal("writer never started")
	}
	acquired := s.acquireLive(t.Context())
	close(w.release)
	if err := <-finished; err == nil || !acquired || len(s.slots) != 2 {
		t.Fatal("speculative I/O blocked live playback")
	}
	if err := s.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
}
