package library

import (
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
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

// A folder written differently is still the same folder, not a link.
func TestUnlinkedPathIgnoresSpelling(t *testing.T) {
	dir := t.TempDir()
	for _, path := range []string{dir, strings.ToUpper(dir), strings.ToLower(dir)} {
		if !unlinkedPath(path) {
			t.Errorf("%s counts as a link", path)
		}
	}
	link := filepath.Join(t.TempDir(), "junction")
	if out, err := exec.CommandContext(t.Context(), "cmd", "/c", "mklink", "/J", link, dir).CombinedOutput(); err != nil {
		t.Fatalf("%v: %s", err, out)
	}
	if unlinkedPath(link) || unlinkedPath(filepath.Join(link, "sub")) {
		t.Error("a junction does not count as a link")
	}
}
