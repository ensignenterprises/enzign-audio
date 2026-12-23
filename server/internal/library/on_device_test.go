package library

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// deviceLibrary indexes two songs and returns a service whose prober calls
// during before it reads each file of a later scan.
func deviceLibrary(t *testing.T) (svc *Service, dir string, during *func(name string)) {
	t.Helper()
	dir = t.TempDir()
	putSyntheticFile(t, dir, "a/keep.mp3", "Keep")
	putSyntheticFile(t, dir, "b/drop.mp3", "Drop")
	hook := func(string) {}
	during = &hook
	svc = newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}},
		probeFileFunc(func(ctx context.Context, f *os.File) (probe.Result, error) {
			(*during)(filepath.Base(f.Name()))
			return syntheticTags(ctx, f)
		}))
	completedScan(t, svc, latestScan(t, svc).Id)
	svc.KeepOnDevice(dir)
	return svc, dir, during
}

// A deleted file must neither fail the scan that would add a new import nor
// come back when the scan had already read it.
func TestDeletingDuringAScan(t *testing.T) {
	for name, victim := range map[string]string{
		"before the scan reads it": "keep.mp3",
		"while the scan reads it":  "drop.mp3",
		"before the scan saves it": "new.mp3", // Read last, just before the batch is saved.
	} {
		t.Run(name, func(t *testing.T) {
			svc, dir, during := deviceLibrary(t)
			id := libraryHit(t, svc, "Drop").Id
			putSyntheticFile(t, dir, "c/new.mp3", "New")
			deleted := false
			*during = func(file string) {
				if file == victim && !deleted {
					deleted = true
					if err := svc.deleteTrack(t.Context(), id); err != nil {
						t.Error(err)
					}
				}
			}
			started, err := svc.startScan(scanOptions{full: true})
			if err != nil {
				t.Fatal(err)
			}
			if scan := completedScan(t, svc, started.Id); scan.State != apigen.Completed {
				t.Fatalf("scan = %+v", scan)
			}
			if !deleted {
				t.Fatal("the scan never read the file")
			}
			libraryHit(t, svc, "Keep")
			libraryHit(t, svc, "New")
			query, err := searchQuery("Drop")
			if err != nil {
				t.Fatal(err)
			}
			if page, err := svc.store.browse().Search(t.Context(), query, 10, 0); err != nil || len(page) != 0 {
				t.Fatalf("the deleted song is listed again: %+v, %v", page, err)
			}
		})
	}
}

// On a server a file missing mid-scan can mean the storage went away, so the
// scan still stops rather than carry on to pruning.
func TestAFileMissingDuringAServerScanStopsIt(t *testing.T) {
	svc, dir, during := deviceLibrary(t)
	svc.deletes.Store(false)
	*during = func(file string) {
		if file == "keep.mp3" {
			_ = os.Remove(filepath.Join(dir, "b", "drop.mp3"))
		}
	}
	started, err := svc.startScan(scanOptions{full: true})
	if err != nil {
		t.Fatal(err)
	}
	if scan := completedScan(t, svc, started.Id); scan.State != apigen.Failed || scan.Removed != 0 {
		t.Fatalf("scan = %+v", scan)
	}
}

func TestServersRefuseDeletes(t *testing.T) {
	svc, dir, _ := deviceLibrary(t)
	svc.deletes.Store(false)
	if err := svc.deleteTrack(t.Context(), libraryHit(t, svc, "Drop").Id); !errors.Is(err, errNoDeletes) {
		t.Fatalf("got %v, want %v", err, errNoDeletes)
	}
	if _, err := os.Stat(filepath.Join(dir, "b", "drop.mp3")); err != nil {
		t.Fatal(err)
	}
}
