package library

import (
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

func TestRootPathRejectsWindowsReparseAncestor(t *testing.T) {
	base, parent := t.TempDir(), t.TempDir()
	putSyntheticFile(t, parent, "library/track.mp3", "Song")
	link := filepath.Join(base, "linked")
	if err := os.Symlink(parent, link); err != nil {
		t.Skipf("cannot create Windows directory symlink: %v", err)
	}
	if _, err := checkRootPath(filepath.Join(link, "library")); !errors.Is(err, errReparseRoot) {
		t.Fatalf("root path check: %v", err)
	}
}

func TestWindowsRenameGetsNewTrackID(t *testing.T) {
	dir := t.TempDir()
	path := putSyntheticFile(t, dir, "original.mp3", "Song")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, probeFileFunc(syntheticTags))
	completedScan(t, svc, latestScan(t, svc).Id)
	first := libraryHit(t, svc, "Song")
	if err := os.Rename(path, filepath.Join(dir, "renamed.mp3")); err != nil {
		t.Fatal(err)
	}
	scan := rescan(t, svc)
	if scan.State != apigen.Completed || scan.Added != 1 || scan.Removed != 1 || libraryHit(t, svc, "Song").Id == first.Id {
		t.Fatalf("Windows rename scan = %+v", scan)
	}
}
