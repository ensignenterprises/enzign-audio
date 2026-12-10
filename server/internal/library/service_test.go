package library

import (
	"context"
	"errors"
	"io"
	"log/slog"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

type probeFileFunc func(context.Context, *os.File) (probe.Result, error)

func (probeFileFunc) Check(context.Context) error { return nil }

func (p probeFileFunc) ProbeFile(ctx context.Context, file *os.File) (probe.Result, error) {
	return p(ctx, file)
}

func testDatabase(t *testing.T) *db.DB {
	t.Helper()
	database, err := db.Open(filepath.Join(t.TempDir(), "library.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	return database
}

func newTestService(t *testing.T, database *db.DB, roots []config.LibraryRoot, prober Prober) *Service {
	t.Helper()
	return newTestServiceWithWorkers(t, database, roots, prober, 1)
}

func newTestServiceWithWorkers(t *testing.T, database *db.DB, roots []config.LibraryRoot, prober Prober, workers int) *Service {
	t.Helper()
	svc, err := New(t.Context(), database, roots, prober, workers, slog.New(slog.NewTextHandler(io.Discard, nil)))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		defer cancel()
		_ = svc.Close(ctx)
	})
	return svc
}

func putSyntheticFile(t *testing.T, root, relative, content string) string {
	t.Helper()
	path := filepath.Join(root, relative)
	if err := os.MkdirAll(filepath.Dir(path), 0o750); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

func latestScan(t *testing.T, s *Service) apigen.LibraryScan {
	t.Helper()
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.scans) == 0 {
		t.Fatal("no startup scan")
	}
	return s.scans[len(s.scans)-1]
}

func completedScan(t *testing.T, s *Service, id string) apigen.LibraryScan {
	t.Helper()
	timeout := time.NewTimer(5 * time.Second)
	defer timeout.Stop()
	tick := time.NewTicker(time.Millisecond)
	defer tick.Stop()
	for {
		scan, err := s.scanStatus(id)
		if err != nil {
			t.Fatal(err)
		}
		if scan.State != apigen.Running {
			return scan
		}
		select {
		case <-timeout.C:
			t.Fatal("scan did not finish")
		case <-tick.C:
		}
	}
}

func rescan(t *testing.T, s *Service) apigen.LibraryScan {
	t.Helper()
	scan, err := s.startScan(t.Context(), scanOptions{})
	if err != nil {
		t.Fatal(err)
	}
	return completedScan(t, s, scan.Id)
}

func TestIncrementalScanUpdatesAndRemovesFiles(t *testing.T) {
	dir := t.TempDir()
	track := putSyntheticFile(t, dir, "Album/01.MP3", "First")
	deleted := putSyntheticFile(t, dir, "Album/02.flac", "Second")
	putSyntheticFile(t, dir, ".hidden.mp3", "Hidden")
	putSyntheticFile(t, dir, ".ignored/song.mp3", "Hidden Directory")
	putSyntheticFile(t, dir, "Album/art.png", "Image")
	putSyntheticFile(t, dir, "Album/03.ogg", "broken")
	if runtime.GOOS != "windows" {
		if err := os.Symlink(dir, filepath.Join(dir, "Album", "loop")); err != nil {
			t.Fatal(err)
		}
		if err := os.Symlink(track, filepath.Join(dir, "linked.mp3")); err != nil {
			t.Fatal(err)
		}
	}
	var calls []string
	prober := probeFileFunc(func(_ context.Context, file *os.File) (probe.Result, error) {
		calls = append(calls, filepath.Base(file.Name()))
		data, err := io.ReadAll(file)
		if err != nil {
			return probe.Result{}, err
		}
		if string(data) == "broken" {
			return probe.Result{}, probe.ErrInvalidMedia
		}
		return probe.Result{Tags: probe.Tags{Title: string(data)}}, nil
	})
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, prober)
	initial := completedScan(t, svc, latestScan(t, svc).Id)
	if initial.State != apigen.Completed || initial.Added != 2 || initial.Skipped != 1 || initial.FinishedAt == nil {
		t.Fatalf("initial scan: %+v", initial)
	}
	search := func(query string) []apigen.LibrarySearchHit {
		t.Helper()
		hits, err := svc.store.search(t.Context(), query, page{limit: 50})
		if err != nil {
			t.Fatal(err)
		}
		return hits
	}
	first := search("First")
	if len(first) != 1 || first[0].AlbumId == nil {
		t.Fatalf("initial search: %+v", first)
	}

	unchanged := rescan(t, svc)
	if unchanged.Unchanged != 2 || unchanged.Updated != 0 || unchanged.Added != 0 || unchanged.Removed != 0 {
		t.Fatalf("unchanged scan: %+v", unchanged)
	}
	if got := libraryHit(t, svc, "First"); got.Id != first[0].Id {
		t.Fatalf("unchanged path got track ID %s, want %s", got.Id, first[0].Id)
	}
	if err := os.Remove(deleted); err != nil {
		t.Fatal(err)
	}
	putSyntheticFile(t, dir, "Album/01.MP3", "Revised")
	updated := rescan(t, svc)
	if updated.State != apigen.Completed || updated.Updated != 1 || updated.Removed != 1 {
		t.Fatalf("changed scan: %+v", updated)
	}
	got := search("Revised")
	if len(got) != 1 || got[0].Id != first[0].Id || got[0].AlbumId == nil || *got[0].AlbumId != *first[0].AlbumId {
		t.Fatalf("updated search: %+v, initial search: %+v", got, first)
	}
	if stale := search("First OR Second"); len(stale) > 0 {
		t.Fatalf("stale search hits: %+v", stale)
	}
	wantCalls := []string{"01.MP3", "02.flac", "03.ogg", "03.ogg", "01.MP3", "03.ogg"}
	if !slices.Equal(calls, wantCalls) {
		t.Fatalf("probed %v, want %v", calls, wantCalls)
	}
}

func TestUnavailableRootPreservesIndexedTracks(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "mount")
	putSyntheticFile(t, dir, "chapter.mp3", "part")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Spoken, Path: dir}},
		probeFileFunc(syntheticTags))
	initial := completedScan(t, svc, latestScan(t, svc).Id)
	if initial.State != apigen.Completed || initial.Added != 1 {
		t.Fatalf("initial scan: %+v", initial)
	}
	if err := os.Rename(dir, dir+"-unavailable"); err != nil {
		t.Fatal(err)
	}
	scan := rescan(t, svc)
	if scan.State != apigen.Failed || scan.FailedRoots != 1 || scan.UnavailableRoots == nil || *scan.UnavailableRoots != 1 || scan.Removed != 0 {
		t.Fatalf("unavailable root scan: %+v", scan)
	}
	books, err := svc.store.books(t.Context(), page{limit: 10})
	if err != nil || len(books) != 1 || books[0].PartCount != 1 {
		t.Fatalf("books = %+v, %v", books, err)
	}
}

func TestScanCoalescesAndCancelsOnClose(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "slow.wav", "audio")
	entered := make(chan struct{})
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}},
		probeFileFunc(func(ctx context.Context, _ *os.File) (probe.Result, error) {
			close(entered)
			<-ctx.Done()
			return probe.Result{}, ctx.Err()
		}))
	select {
	case <-entered:
	case <-time.After(5 * time.Second):
		t.Fatal("startup scan did not reach FFprobe")
	}
	first := latestScan(t, svc)
	second, err := svc.startScan(t.Context(), scanOptions{})
	if err != nil || first.Id != second.Id || second.State != apigen.Running {
		t.Fatalf("first = %+v, second = %+v, %v", first, second, err)
	}
	if err := svc.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	canceled := completedScan(t, svc, first.Id)
	if canceled.State != apigen.Canceled || canceled.Added != 0 || canceled.FinishedAt == nil {
		t.Fatalf("canceled scan: %+v", canceled)
	}
	if _, err := svc.startScan(t.Context(), scanOptions{}); !errors.Is(err, errScanUnavailable) {
		t.Fatalf("start after close: %v", err)
	}
}

// A request canceled while waiting to register must not start a scan: its
// admin authorization may already have been revoked.
func TestCanceledRequestDoesNotStartScan(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "one.mp3", "One")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	first := completedScan(t, svc, latestScan(t, svc).Id)
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	if _, err := svc.startScan(ctx, scanOptions{}); !errors.Is(err, context.Canceled) {
		t.Fatalf("start with canceled request = %v, want context.Canceled", err)
	}
	if latest := latestScan(t, svc); latest.Id != first.Id {
		t.Fatalf("a canceled request started scan %s", latest.Id)
	}
}
