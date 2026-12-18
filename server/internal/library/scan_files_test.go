package library

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func TestIndexFilesScansOnlyNamedFiles(t *testing.T) {
	dir := t.TempDir()
	gone := putSyntheticFile(t, dir, "gone.mp3", "Gone")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 1 {
		t.Fatalf("initial scan = %+v", initial)
	}
	rootID := svc.UploadRoots()[0].ID
	// A deleted file and an unrelated new file are left for the next full scan.
	if err := os.Remove(gone); err != nil {
		t.Fatal(err)
	}
	putSyntheticFile(t, dir, "other.mp3", "Other")
	putSyntheticFile(t, dir, "Uploads/new.mp3", "Uploaded")

	started, err := svc.IndexFiles(rootID, []string{"Uploads/new.mp3"})
	if err != nil {
		t.Fatal(err)
	}
	scan := completedScan(t, svc, started.Id)
	if scan.State != apigen.Completed || scan.Added != 1 || scan.Removed != 0 || *scan.Discovered != 1 {
		t.Fatalf("file scan = %+v", scan)
	}
	libraryHit(t, svc, "Uploaded")
	libraryHit(t, svc, "Gone")

	for _, bad := range []string{"../x.mp3", "/abs.mp3", "a/../b.mp3", "notes.txt", ""} {
		if _, err := svc.IndexFiles(rootID, []string{bad}); !errors.Is(err, errFilePath) {
			t.Errorf("%q = %v", bad, err)
		}
	}
	if full := rescan(t, svc); full.Added != 1 || full.Removed != 1 {
		t.Fatalf("next full scan = %+v", full)
	}
}

func TestUploadRootsListsAvailableFolders(t *testing.T) {
	dir := t.TempDir()
	missing := filepath.Join(t.TempDir(), "missing")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
		{Kind: config.Spoken, Path: dir}, {Kind: config.Music, Path: missing},
	}, probeFileFunc(syntheticTags))
	roots := svc.UploadRoots()
	if len(roots) != 1 || roots[0].Path != dir || roots[0].Kind != config.Spoken {
		t.Fatalf("roots = %+v", roots)
	}
}

// A library scan requested while a one-file scan runs must still happen.
func TestFullScanRequestedDuringFileScanRunsNext(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "a.mp3", "A")
	release := make(chan struct{})
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}},
		probeFileFunc(func(ctx context.Context, file *os.File) (probe.Result, error) {
			if filepath.Base(file.Name()) == "slow.mp3" {
				<-release
			}
			return syntheticTags(ctx, file)
		}))
	completedScan(t, svc, latestScan(t, svc).Id)
	putSyntheticFile(t, dir, "slow.mp3", "Slow")
	putSyntheticFile(t, dir, "b.mp3", "B")
	fileScan, err := svc.IndexFiles(svc.UploadRoots()[0].ID, []string{"slow.mp3"})
	if err != nil {
		t.Fatal(err)
	}
	joined, err := svc.startScan(scanOptions{full: true})
	if err != nil || joined.Id != fileScan.Id {
		t.Fatalf("joined = %+v, %v", joined, err)
	}
	close(release)
	completedScan(t, svc, fileScan.Id)
	var next apigen.LibraryScan
	for next = latestScan(t, svc); next.Id == fileScan.Id; next = latestScan(t, svc) {
		time.Sleep(10 * time.Millisecond)
	}
	if done := completedScan(t, svc, next.Id); done.Added != 1 || *done.Discovered != 3 {
		t.Fatalf("queued full scan = %+v", done)
	}
}

// A status request for a queued upload must follow the scan that will see it.
func TestUploadDuringScanReturnsQueuedScanID(t *testing.T) {
	dir := t.TempDir()
	release := make(chan struct{})
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}},
		probeFileFunc(func(ctx context.Context, file *os.File) (probe.Result, error) {
			if filepath.Base(file.Name()) == "slow.mp3" {
				select {
				case <-ctx.Done():
					return probe.Result{}, ctx.Err()
				case <-release:
				}
			}
			return syntheticTags(ctx, file)
		}))
	completedScan(t, svc, latestScan(t, svc).Id)
	rootID := svc.UploadRoots()[0].ID
	putSyntheticFile(t, dir, "slow.mp3", "Slow")
	putSyntheticFile(t, dir, "new.mp3", "New")
	first, err := svc.IndexFiles(rootID, []string{"slow.mp3"})
	if err != nil {
		t.Fatal(err)
	}
	next, err := svc.IndexFiles(rootID, []string{"new.mp3"})
	if err != nil || first.Id == next.Id {
		t.Fatalf("queued scan = %+v, %v; running scan = %+v", next, err, first)
	}
	if waiting, err := svc.scanStatus(next.Id); err != nil || waiting.State != apigen.Running {
		t.Fatalf("waiting scan = %+v, %v", waiting, err)
	}
	close(release)
	if done := completedScan(t, svc, next.Id); done.State != apigen.Completed || done.Added != 1 {
		t.Fatalf("queued scan = %+v", done)
	}
	libraryHit(t, svc, "New")
}

// An upload's one-file scan must not cancel the retry for another root
// that is still unavailable.
func TestFileScanKeepsRetryForUnavailableRoot(t *testing.T) {
	music := t.TempDir()
	missing := filepath.Join(t.TempDir(), "share")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
		{Kind: config.Music, Path: music}, {Kind: config.Spoken, Path: missing},
	}, probeFileFunc(syntheticTags))
	completedScan(t, svc, latestScan(t, svc).Id)
	svc.mu.Lock()
	pending, retries := svc.retry != nil, svc.retries
	svc.mu.Unlock()
	if !pending || retries != 1 {
		t.Fatalf("startup retry: pending=%v retries=%d", pending, retries)
	}
	putSyntheticFile(t, music, "new.mp3", "New")
	started, err := svc.IndexFiles(svc.UploadRoots()[0].ID, []string{"new.mp3"})
	if err != nil {
		t.Fatal(err)
	}
	completedScan(t, svc, started.Id)
	svc.mu.Lock()
	defer svc.mu.Unlock()
	if svc.retry == nil || svc.retries != 1 {
		t.Fatalf("file scan changed the retry: pending=%v retries=%d", svc.retry != nil, svc.retries)
	}
}
