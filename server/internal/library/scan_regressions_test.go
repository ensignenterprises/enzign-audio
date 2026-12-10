package library

import (
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func syntheticTags(_ context.Context, file *os.File) (probe.Result, error) {
	data, err := io.ReadAll(file)
	return probe.Result{Tags: probe.Tags{Title: string(data)}, Duration: time.Second}, err
}

func TestDiscoveredPathCannotEscapeRoot(t *testing.T) {
	dir := t.TempDir()
	outside := t.TempDir()
	putSyntheticFile(t, dir, "sub/track.mp3", "inside")
	putSyntheticFile(t, outside, "track.mp3", "outside")
	r := rootScan{root: root{LibraryRoot: config.LibraryRoot{Path: dir, Kind: config.Music}}}
	if err := r.open(rootIdentity); err != nil {
		t.Fatal(err)
	}
	defer func() { _ = r.dir.Close() }()
	var found []candidate
	if err := r.walk(t.Context(), ".", func(entry candidate) error {
		found = append(found, entry)
		return nil
	}); err != nil || len(found) != 1 {
		t.Fatalf("discovered %v, %v", found, err)
	}
	if err := os.Rename(filepath.Join(dir, "sub"), filepath.Join(dir, "old")); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(dir, "sub")); err != nil {
		t.Skipf("cannot create test symlink: %v", err)
	}

	s := Service{prober: probeFileFunc(func(_ context.Context, file *os.File) (probe.Result, error) {
		t.Errorf("probe opened replaced location: %s", file.Name())
		return probe.Result{}, nil
	})}
	got, err := s.probePath(t.Context(), r.dir, found[0], catalogFile{}, false)
	if !errors.Is(err, errAudioChanged) {
		t.Fatalf("result = %+v, %v", got, err)
	}
}

func TestDirectoryWalkCannotFollowSwappedDirectoryOutsideRoot(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "a.mp3", "first")
	putSyntheticFile(t, dir, "z-sub/track.mp3", "inside")
	outside := t.TempDir()
	putSyntheticFile(t, outside, "track.mp3", "outside")
	link := filepath.Join(dir, ".replacement")
	if err := os.Symlink(outside, link); err != nil {
		t.Skipf("cannot create test symlink: %v", err)
	}
	r := rootScan{root: root{LibraryRoot: config.LibraryRoot{Path: dir, Kind: config.Music}}}
	if err := r.open(rootIdentity); err != nil {
		t.Fatal(err)
	}
	defer func() { _ = r.dir.Close() }()
	var found int
	err := r.walk(t.Context(), ".", func(_ candidate) error {
		found++
		if found == 1 {
			if err := os.Rename(filepath.Join(dir, "z-sub"), filepath.Join(dir, ".old")); err != nil {
				t.Fatal(err)
			}
			if err := os.Rename(link, filepath.Join(dir, "z-sub")); err != nil {
				t.Fatal(err)
			}
		}
		return nil
	})
	if err == nil || found != 1 {
		t.Fatalf("discovered %d after swapping directory for symlink, error %v", found, err)
	}
}

func TestChangedRootDeviceBlocksPruningUntilAccepted(t *testing.T) {
	dir, other := t.TempDir(), t.TempDir()
	chapter := putSyntheticFile(t, dir, "chapter.mp3", "Chapter")
	song := putSyntheticFile(t, other, "song.mp3", "Song")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
		{Kind: config.Spoken, Path: dir}, {Kind: config.Music, Path: other},
	}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 2 {
		t.Fatalf("initial scan = %+v", initial)
	}
	// Change only the device component and leave a stray audio file under
	// the mount point. The other root also has a deletion ready to prune.
	svc.rootIdentity = func(dirHandle *os.Root, info fs.FileInfo) (string, error) {
		id, err := rootIdentity(dirHandle, info)
		if dirHandle.Name() == dir {
			_, inode, _ := strings.Cut(id, ":")
			return "replacement:" + inode, err
		}
		return id, err
	}
	putSyntheticFile(t, dir, "stray.mp3", "Stray")
	for _, path := range []string{chapter, song} {
		if err := os.Remove(path); err != nil {
			t.Fatal(err)
		}
	}
	rejected := rescan(t, svc)
	if rejected.State != apigen.Failed || rejected.UnavailableRoots == nil || *rejected.UnavailableRoots != 1 ||
		rejected.Added != 0 || rejected.Removed != 0 {
		t.Fatalf("unaccepted root scan = %+v", rejected)
	}
	libraryHit(t, svc, "Chapter")
	libraryHit(t, svc, "Song")

	started, err := svc.startScan(scanOptions{acceptRootChanges: true})
	if err != nil {
		t.Fatal(err)
	}
	accepted := completedScan(t, svc, started.Id)
	if accepted.State != apigen.Completed || accepted.Added != 1 || accepted.Removed != 2 {
		t.Fatalf("accepted root scan = %+v", accepted)
	}
	if next := rescan(t, svc); next.State != apigen.Completed || next.Unchanged != 1 {
		t.Fatalf("next scan = %+v", next)
	}
}

func TestIncrementalScanDetectsChangesWithPreservedSizeAndMtime(t *testing.T) {
	dir := t.TempDir()
	path := putSyntheticFile(t, dir, "edition.mp3", "First")
	stamp := time.Unix(1700000000, 0)
	if err := os.Chtimes(path, stamp, stamp); err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if identity, _ := changeToken(info); identity == "" {
		t.Skip("filesystem change token unavailable on this platform")
	}
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 1 {
		t.Fatalf("initial scan = %+v", initial)
	}
	first := libraryHit(t, svc, "First")
	putSyntheticFile(t, dir, "edition.mp3", "Ninth")
	if err := os.Chtimes(path, stamp, stamp); err != nil {
		t.Fatal(err)
	}
	scan := rescan(t, svc)
	if scan.Updated != 1 {
		t.Fatalf("edited scan = %+v", scan)
	}
	if got := libraryHit(t, svc, "Ninth"); got.Id != first.Id {
		t.Fatalf("track ID changed: %s became %s", first.Id, got.Id)
	}
}

func TestCloseDeadlineWhileScanIsStalled(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "slow.mp3", "sample")
	entered := make(chan struct{})
	release := make(chan struct{})
	unblock := sync.OnceFunc(func() { close(release) })
	database := testDatabase(t)
	svc := newTestService(t, database, []config.LibraryRoot{{Kind: config.Music, Path: dir}},
		probeFileFunc(func(ctx context.Context, file *os.File) (probe.Result, error) {
			close(entered)
			<-release // Simulate filesystem I/O that ignores cancellation.
			return syntheticTags(ctx, file)
		}))
	defer unblock()
	awaitScanSignal(t, entered)
	id := latestScan(t, svc).Id
	ctx, cancel := context.WithTimeout(t.Context(), 25*time.Millisecond)
	defer cancel()
	closed := make(chan error, 1)
	go func() { closed <- svc.Close(ctx) }()
	select {
	case err := <-closed:
		if !errors.Is(err, context.DeadlineExceeded) {
			t.Fatalf("Close returned %v", err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("Close blocked on the scanner")
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	unblock()
	final := completedScan(t, svc, id)
	if final.State != apigen.Canceled || final.Added != 0 || final.Updated != 0 {
		t.Fatalf("late scan = %+v", final)
	}
}

func TestScanCommitsAndPublishesProgressBeforeRootFinishes(t *testing.T) {
	dir := t.TempDir()
	for i := range scanBatchSize + 2 {
		putSyntheticFile(t, dir, fmt.Sprintf("%04d.mp3", i), "sample")
	}
	firstProbes := make(chan struct{}, 2)
	lastProbes := make(chan struct{}, 2)
	releaseFirst := make(chan struct{})
	releaseLast := make(chan struct{})
	unblockFirst := sync.OnceFunc(func() { close(releaseFirst) })
	unblockLast := sync.OnceFunc(func() { close(releaseLast) })
	var started, active atomic.Int32
	svc := newTestServiceWithWorkers(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}},
		probeFileFunc(func(ctx context.Context, file *os.File) (probe.Result, error) {
			if n := active.Add(1); n > 2 {
				t.Errorf("started %d concurrent probes, limit is 2", n)
			}
			defer active.Add(-1)
			switch n := started.Add(1); {
			case n <= 2:
				firstProbes <- struct{}{}
				<-releaseFirst
			case n > scanBatchSize:
				lastProbes <- struct{}{}
				<-releaseLast
			}
			return syntheticTags(ctx, file)
		}), 2)
	defer unblockFirst()
	defer unblockLast()
	awaitScanSignal(t, firstProbes)
	awaitScanSignal(t, firstProbes)
	first := latestScan(t, svc)
	if active.Load() != 2 || first.State != apigen.Running || first.Discovered == nil || *first.Discovered != scanBatchSize {
		t.Fatalf("progress while initial probes wait = %+v", first)
	}
	unblockFirst()
	awaitScanSignal(t, lastProbes)
	awaitScanSignal(t, lastProbes)
	progress := latestScan(t, svc)
	if progress.State != apigen.Running || progress.Added != scanBatchSize {
		t.Fatalf("progress before last batch = %+v", progress)
	}
	albums, err := svc.store.albums(t.Context(), page{limit: 10})
	if err != nil || len(albums) != 1 || albums[0].TrackCount != scanBatchSize {
		t.Fatalf("catalog during scan = %+v, %v", albums, err)
	}
	unblockLast()
	final := completedScan(t, svc, first.Id)
	if final.State != apigen.Completed || final.Added != scanBatchSize+2 {
		t.Fatalf("final = %+v", final)
	}
}

func awaitScanSignal(t *testing.T, ch <-chan struct{}) {
	t.Helper()
	select {
	case <-ch:
	case <-time.After(5 * time.Second):
		t.Fatal("scan did not reach expected point")
	}
}

func libraryHit(t *testing.T, svc *Service, input string) apigen.LibrarySearchHit {
	t.Helper()
	query, err := searchQuery(input)
	if err != nil {
		t.Fatal(err)
	}
	got, err := svc.store.search(t.Context(), query, page{limit: 10})
	if err != nil || len(got) != 1 {
		t.Fatalf("search %q = %+v, %v", input, got, err)
	}
	return got[0]
}

func TestSearchNormalizesIndexAndQueryToNFC(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "composed.mp3", "한글")
	putSyntheticFile(t, dir, "decomposed.mp3", "가나")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 2 {
		t.Fatalf("initial scan = %+v", initial)
	}
	if got := libraryHit(t, svc, "한글"); got.Title != "한글" {
		t.Fatalf("decomposed query result = %+v", got)
	}
	if got := libraryHit(t, svc, "가나"); got.Title != "가나" {
		t.Fatalf("composed query result = %+v", got)
	}
}

func TestNonRegularReplacementPrunesTrack(t *testing.T) {
	for _, replacement := range []string{"directory", "symlink"} {
		t.Run(replacement, func(t *testing.T) {
			root := t.TempDir()
			path := putSyntheticFile(t, root, "original.mp3", "Original")
			svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: root}}, probeFileFunc(syntheticTags))
			if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 1 {
				t.Fatalf("initial scan = %+v", initial)
			}
			if err := os.Remove(path); err != nil {
				t.Fatal(err)
			}
			if replacement == "directory" {
				if err := os.Mkdir(path, 0o750); err != nil {
					t.Fatal(err)
				}
			} else {
				target := putSyntheticFile(t, t.TempDir(), "target.mp3", "Outside")
				if err := os.Symlink(target, path); err != nil {
					t.Skipf("cannot create test symlink: %v", err)
				}
			}
			scan := rescan(t, svc)
			if scan.State != apigen.Completed || scan.Removed != 1 || scan.Discovered == nil || *scan.Discovered != 0 {
				t.Fatalf("replacement scan = %+v", scan)
			}
			albums, err := svc.store.albums(t.Context(), page{limit: 10})
			if err != nil || len(albums) != 0 {
				t.Fatalf("albums after pruning = %+v, %v", albums, err)
			}
		})
	}
}
