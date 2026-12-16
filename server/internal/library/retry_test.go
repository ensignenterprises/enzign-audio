package library

import (
	"path/filepath"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// A NAS can start the server before the share holding the library is
// mounted. The library must appear once the share does, without a restart
// or a manual scan.
func TestUnavailableRootIsScannedAgainWhenItAppears(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "share")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}},
		probeFileFunc(syntheticTags))
	startup := completedScan(t, svc, latestScan(t, svc).Id)
	if startup.UnavailableRoots == nil || *startup.UnavailableRoots != 1 {
		t.Fatalf("startup scan: %+v", startup)
	}

	svc.mu.Lock()
	svc.retryBase = 10 * time.Millisecond
	svc.mu.Unlock()
	// The startup scan's retry used the production delay; this one uses the short one.
	rescan(t, svc)
	putSyntheticFile(t, dir, "track.wav", "audio")

	deadline := time.Now().Add(10 * time.Second)
	for {
		scan := latestScan(t, svc)
		if scan.State == apigen.Completed && scan.Added == 1 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("library was not scanned again after the folder appeared: %+v", scan)
		}
		time.Sleep(10 * time.Millisecond)
	}
	svc.mu.Lock()
	defer svc.mu.Unlock()
	if svc.retry != nil || svc.retries != 0 {
		t.Fatalf("retry still pending after a complete scan: retries=%d", svc.retries)
	}
}

func TestUnavailableRootRetriesStop(t *testing.T) {
	svc := newTestService(t, testDatabase(t),
		[]config.LibraryRoot{{Kind: config.Music, Path: filepath.Join(t.TempDir(), "gone")}},
		probeFileFunc(syntheticTags))
	completedScan(t, svc, latestScan(t, svc).Id)
	svc.mu.Lock()
	svc.retryBase = time.Millisecond
	svc.mu.Unlock()
	svc.SetScanInterval(time.Hour)
	svc.mu.Lock()
	pending := svc.scheduled != nil
	svc.mu.Unlock()
	if pending {
		t.Fatal("scheduled a second timer during an unavailable-root retry")
	}
	rescan(t, svc)

	deadline := time.Now().Add(10 * time.Second)
	for {
		svc.mu.Lock()
		done := svc.retries >= unavailableRetries && svc.retry == nil && svc.done == nil
		svc.mu.Unlock()
		if done {
			svc.mu.Lock()
			resumed := svc.scheduled != nil
			svc.mu.Unlock()
			if !resumed {
				t.Fatal("periodic scans did not resume at retry limit")
			}
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("retries did not stop")
		}
		time.Sleep(10 * time.Millisecond)
	}
}
