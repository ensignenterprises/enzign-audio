package library

import (
	"context"
	"os"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func TestAutomaticScanDiscoversNewFilesAndStops(t *testing.T) {
	dir := t.TempDir()
	started := make(chan struct{}, 1)
	release := make(chan struct{})
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(func(ctx context.Context, f *os.File) (probe.Result, error) {
		started <- struct{}{}
		select {
		case <-ctx.Done():
			return probe.Result{}, ctx.Err()
		case <-release:
			return syntheticTags(ctx, f)
		}
	}))
	completedScan(t, svc, latestScan(t, svc).Id)
	putSyntheticFile(t, dir, "new.mp3", "New")
	svc.SetScanInterval(20 * time.Millisecond)
	select {
	case <-started:
	case <-time.After(scanTestDeadline):
		t.Fatal("automatic scan never started")
	}
	svc.mu.Lock()
	activeTimer := svc.scheduled != nil
	svc.mu.Unlock()
	if activeTimer {
		t.Fatal("timer still active during scan")
	}
	svc.SetScanInterval(0)
	close(release)
	scan := completedScan(t, svc, latestScan(t, svc).Id)
	if scan.Added != 1 {
		t.Fatalf("automatic scan: %+v", scan)
	}
	svc.mu.Lock()
	pending := svc.scheduled != nil
	svc.mu.Unlock()
	if pending {
		t.Fatal("disabling did not cancel interval")
	}
	svc.SetScanInterval(time.Hour)
	svc.mu.Lock()
	first := svc.scheduled
	svc.mu.Unlock()
	rescan(t, svc)
	svc.mu.Lock()
	second := svc.scheduled
	svc.mu.Unlock()
	if first == nil || second == nil || second == first {
		t.Fatal("manual scan did not reset interval")
	}
	if err := svc.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	svc.mu.Lock()
	defer svc.mu.Unlock()
	if svc.scheduled != nil {
		t.Fatal("scheduled timer retained after close")
	}
}
