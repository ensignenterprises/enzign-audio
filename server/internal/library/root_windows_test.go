package library

import (
	"errors"
	"os"
	"path/filepath"
	"testing"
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
