package library

import (
	"io/fs"
	"os"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

func TestTrackIDSurvivesRemountAtSamePath(t *testing.T) {
	base := t.TempDir()
	dir := filepath.Join(base, "mount")
	path := putSyntheticFile(t, dir, "album/song.mp3", "Song")
	replacement := filepath.Join(base, "replacement")
	putSyntheticFile(t, replacement, "album/song.mp3", "Song")
	before := openedFileInfo(t, path)
	roots := []config.LibraryRoot{{Kind: config.Music, Path: dir}}
	database := testDatabase(t)
	svc := newTestService(t, database, roots, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 1 {
		t.Fatalf("initial scan = %+v", initial)
	}
	first := libraryHit(t, svc, "Song")
	if err := os.Rename(dir, filepath.Join(base, "previous")); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(replacement, dir); err != nil {
		t.Fatal(err)
	}
	if after := openedFileInfo(t, path); os.SameFile(before, after) {
		t.Fatal("replacement at same path must have different stat identity")
	}
	if scan := rescan(t, svc); scan.State != apigen.Completed || scan.Added != 0 || scan.Removed != 0 || scan.Updated+scan.Unchanged != 1 {
		t.Fatalf("scan after remount = %+v", scan)
	}
	if got := libraryHit(t, svc, "Song"); got.Id != first.Id {
		t.Fatalf("after remount track ID = %s, want %s", got.Id, first.Id)
	}
	if err := svc.Close(t.Context()); err != nil {
		t.Fatal(err)
	}
	restarted := newTestService(t, database, roots, probeFileFunc(syntheticTags))
	if scan := completedScan(t, restarted, latestScan(t, restarted).Id); scan.State != apigen.Completed || scan.Unchanged != 1 {
		t.Fatalf("scan after restart = %+v", scan)
	}
	if got := libraryHit(t, restarted, "Song"); got.Id != first.Id {
		t.Fatalf("after restart track ID = %s, want %s", got.Id, first.Id)
	}
}

func openedFileInfo(t *testing.T, path string) fs.FileInfo {
	t.Helper()
	file, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = file.Close() }()
	info, err := file.Stat()
	if err != nil {
		t.Fatal(err)
	}
	return info
}

func TestRenamedTrackGetsNewID(t *testing.T) {
	dir := t.TempDir()
	path := putSyntheticFile(t, dir, "original.mp3", "Song")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 1 {
		t.Fatalf("initial scan = %+v", initial)
	}
	first := libraryHit(t, svc, "Song")
	if err := os.Rename(path, filepath.Join(dir, "renamed.mp3")); err != nil {
		t.Fatal(err)
	}
	if scan := rescan(t, svc); scan.State != apigen.Completed || scan.Added != 1 || scan.Removed != 1 || scan.Updated != 0 {
		t.Fatalf("rename scan = %+v", scan)
	}
	if got := libraryHit(t, svc, "Song"); got.Id == first.Id {
		t.Fatalf("rename retained track ID %s", got.Id)
	}
}
