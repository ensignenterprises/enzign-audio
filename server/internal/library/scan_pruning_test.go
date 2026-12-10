package library

import (
	"os"
	"path/filepath"
	"runtime"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func TestMissingNestedMountGuardsPruning(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "mount/one.mp3", "First")
	putSyntheticFile(t, dir, "mount/two.mp3", "Second")
	putSyntheticFile(t, dir, "local.mp3", "Local")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 3 {
		t.Fatalf("initial scan = %+v", initial)
	}
	mount := filepath.Join(dir, "mount")
	if err := os.Rename(mount, filepath.Join(dir, ".unmounted")); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(mount, 0o750); err != nil {
		t.Fatal(err)
	}
	guarded := rescan(t, svc)
	if guarded.State != apigen.Completed || guarded.Removed != 0 || len(guarded.SuspectRoots) != 1 {
		t.Fatalf("guarded scan = %+v", guarded)
	}
	if got := guarded.SuspectRoots[0]; got.RootId != svc.roots[0].id || got.PreviouslyCataloged != 3 || got.Discovered != 1 {
		t.Fatalf("suspect root = %+v", got)
	}
	libraryHit(t, svc, "First")
	libraryHit(t, svc, "Second")
}

func TestInvalidMediaDoesNotBlockPruning(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "zero-channels.wav", "valid")
	deleted := putSyntheticFile(t, dir, "deleted.wav", "valid")
	prober := shellProber(t, `if [ "$1" = "-version" ]; then exit 0; fi
for input do :; done
if [ "$(cat "$input")" = "corrupt" ]; then
  printf '%s' '{"streams": ['
  exit 1
fi
printf '%s\n' '{"format":{"format_name":"wav"},"streams":[{"codec_type":"audio"}]}'
`)
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, prober)
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 2 {
		t.Fatalf("initial scan = %+v", initial)
	}
	putSyntheticFile(t, dir, "zero-channels.wav", "corrupt")
	if err := os.Remove(deleted); err != nil {
		t.Fatal(err)
	}
	if scan := rescan(t, svc); scan.State != apigen.Completed || scan.Skipped != 1 || scan.Removed != 2 || len(scan.SuspectRoots) != 0 {
		t.Fatalf("corrupt media scan = %+v", scan)
	}
	if got, err := svc.store.trackCount(t.Context(), svc.roots[0].id); got != 0 || err != nil {
		t.Fatalf("catalog holds %d tracks after pruning, error %v", got, err)
	}
}

func TestFailedProbeHealthCheckLeavesCatalogUntouched(t *testing.T) {
	dir := t.TempDir()
	old := putSyntheticFile(t, dir, "original.wav", "Original")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 1 {
		t.Fatalf("initial scan = %+v", initial)
	}
	first := libraryHit(t, svc, "Original")
	if err := os.Remove(old); err != nil {
		t.Fatal(err)
	}
	putSyntheticFile(t, dir, "new.wav", "New")
	// Media calls would succeed and change the catalog if the health check were bypassed.
	svc.prober = shellProber(t, `if [ "$1" = "-version" ]; then exit 1; fi
printf '%s\n' '{"format":{"format_name":"wav"},"streams":[{"codec_type":"audio"}]}'
`)
	if scan := rescan(t, svc); scan.State != apigen.Failed || scan.Added != 0 || scan.Removed != 0 || scan.Discovered == nil || *scan.Discovered != 0 {
		t.Fatalf("unhealthy scan = %+v", scan)
	}
	if got, err := svc.store.trackCount(t.Context(), svc.roots[0].id); got != 1 || err != nil {
		t.Fatalf("catalog holds %d tracks after failed health check, error %v", got, err)
	}
	if got := libraryHit(t, svc, "Original"); got.Id != first.Id {
		t.Fatalf("original track ID = %s, want %s", got.Id, first.Id)
	}
}

func TestProbeFailureOnlyPreventsPruningOfFailedRoot(t *testing.T) {
	failed, healthy := t.TempDir(), t.TempDir()
	retained := putSyntheticFile(t, failed, "gone.wav", "Retained")
	putSyntheticFile(t, failed, "fault.wav", "Fault")
	pruned := putSyntheticFile(t, healthy, "gone.wav", "Pruned")
	putSyntheticFile(t, healthy, "keep.wav", "Kept")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
		{Kind: config.Music, Path: failed}, {Kind: config.Music, Path: healthy},
	}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 4 {
		t.Fatalf("initial scan = %+v", initial)
	}
	for _, path := range []string{retained, pruned} {
		if err := os.Remove(path); err != nil {
			t.Fatal(err)
		}
	}
	putSyntheticFile(t, failed, "fault.wav", "Tool failure")
	// The scan can pass -version and still encounter a process failure on input.
	svc.prober = shellProber(t, `if [ "$1" = "-version" ]; then exit 0; fi
exit 2
`)
	scan := rescan(t, svc)
	if scan.State != apigen.Failed || scan.FailedRoots != 1 || scan.UnavailableRoots == nil || *scan.UnavailableRoots != 0 || scan.Removed != 1 {
		t.Fatalf("scan with probe failure = %+v", scan)
	}
	libraryHit(t, svc, "Retained")
	libraryHit(t, svc, "Kept")
	if hits, err := svc.store.search(t.Context(), "Pruned", page{limit: 10}); err != nil || len(hits) != 0 {
		t.Fatalf("pruned track search = %+v, %v", hits, err)
	}
}

func shellProber(t *testing.T, script string) probe.Prober {
	t.Helper()
	if runtime.GOOS == "windows" {
		t.Skip("requires a POSIX shell")
	}
	path := filepath.Join(t.TempDir(), "ffprobe-stub")
	if err := os.WriteFile(path, []byte("#!/bin/sh\n"+script), 0o700); err != nil {
		t.Fatal(err)
	}
	return probe.Prober{Path: path}
}

// A file the server can't read is skipped and kept, without failing its
// root, so cleanup elsewhere in that root still happens.
func TestUnreadableFileDoesNotBlockPruning(t *testing.T) {
	if runtime.GOOS == "windows" || os.Geteuid() == 0 {
		t.Skip("needs POSIX permissions and a non-root user")
	}
	dir := t.TempDir()
	locked := putSyntheticFile(t, dir, "locked.mp3", "Locked")
	putSyntheticFile(t, dir, "kept.mp3", "Kept")
	deleted := putSyntheticFile(t, dir, "deleted.mp3", "Deleted")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 3 {
		t.Fatalf("initial scan = %+v", initial)
	}
	if err := os.Chmod(locked, 0); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chmod(locked, 0o600) })
	if err := os.Remove(deleted); err != nil {
		t.Fatal(err)
	}
	started, err := svc.startScan(t.Context(), scanOptions{full: true}) // re-probe even unchanged files
	if err != nil {
		t.Fatal(err)
	}
	scan := completedScan(t, svc, started.Id)
	if scan.State != apigen.Completed || scan.FailedRoots != 0 || scan.Removed != 1 || scan.Skipped != 1 {
		t.Fatalf("scan = %+v", scan)
	}
	libraryHit(t, svc, "Locked")
}
