package library

import (
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

func TestAddRootValidatesAndScans(t *testing.T) {
	svc, home, outside := browseFixture(t)
	music := filepath.Join(home, "Music")
	putSyntheticFile(t, music, "Albums/one.mp3", "synthetic audio")
	ctx := t.Context()

	for name, tc := range map[string]struct {
		path string
		kind config.LibraryKind
		want error
	}{
		"bad kind":  {music, "video", errRootKind},
		"relative":  {"Music", config.Music, errFolderPath},
		"outside":   {outside, config.Music, errFolderNotFound},
		"file":      {filepath.Join(home, "notes.txt"), config.Music, errFolderNotFound},
		"traversal": {filepath.Join(music, "..", "..", "outside"), config.Music, errFolderNotFound},
		"missing":   {filepath.Join(home, "Nope"), config.Spoken, errFolderNotFound},
	} {
		if _, err := svc.addRoot(ctx, tc.path, tc.kind); !errors.Is(err, tc.want) {
			t.Errorf("%s: addRoot = %v, want %v", name, err, tc.want)
		}
	}
	if len(svc.rootList()) != 0 {
		t.Fatal("a rejected folder was added")
	}

	added, err := svc.addRoot(ctx, music, config.Music)
	if err != nil || added.managed || added.Path != music {
		t.Fatalf("addRoot = %+v, %v", added, err)
	}
	scan := completedScan(t, svc, latestScan(t, svc).Id)
	if scan.Added != 2 { // the fixture's song.mp3 and Albums/one.mp3
		t.Fatalf("scan after adding = %+v", scan)
	}
	for _, path := range []string{music, filepath.Join(music, "Albums"), home} {
		if _, err := svc.addRoot(ctx, path, config.Spoken); !errors.Is(err, errRootOverlap) {
			t.Errorf("overlapping %q: %v", path, err)
		}
	}
	if _, err := svc.addRoot(ctx, filepath.Join(home, "Books"), config.Spoken); err != nil {
		t.Fatalf("second root: %v", err)
	}
}

func TestRemoveRootKeepsManagedRoots(t *testing.T) {
	database := testDatabase(t)
	managed := t.TempDir()
	svc := newTestService(t, database, []config.LibraryRoot{{Path: managed, Kind: config.Music}}, probeFileFunc(syntheticTags))
	home := t.TempDir()
	svc.places = func() []place { return []place{{name: "Home", path: home}} }
	if err := svc.removeRoot(t.Context(), svc.rootList()[0].id); !errors.Is(err, errRootManaged) {
		t.Fatalf("removing managed root: %v", err)
	}
	if err := svc.removeRoot(t.Context(), "unknown"); !errors.Is(err, errNotFound) {
		t.Fatalf("removing unknown root: %v", err)
	}
	resolved, err := filepath.EvalSymlinks(home)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(filepath.Join(resolved, "Books"), 0o750); err != nil {
		t.Fatal(err)
	}
	added, err := svc.addRoot(t.Context(), filepath.Join(resolved, "Books"), config.Spoken)
	if err != nil {
		t.Fatal(err)
	}
	if err := svc.removeRoot(t.Context(), added.id); err != nil {
		t.Fatal(err)
	}
	// A scan still holding the removed root must not write to it.
	if err := svc.whileRootActive(added.id, func() error { return nil }); !errors.Is(err, errRootRemoved) {
		t.Fatalf("write after removal: %v", err)
	}
	if roots := svc.rootList(); len(roots) != 1 || !roots[0].managed {
		t.Fatalf("roots = %+v", roots)
	}

	// App roots survive a restart.
	if _, err := svc.addRoot(t.Context(), filepath.Join(resolved, "Books"), config.Spoken); err != nil {
		t.Fatal(err)
	}
	restarted := newTestService(t, database, nil, probeFileFunc(syntheticTags))
	if roots := restarted.rootList(); len(roots) != 1 || roots[0].managed || roots[0].Path != filepath.Join(resolved, "Books") {
		t.Fatalf("roots after restart = %+v", roots)
	}
}

// A link swapped in for a folder above an app-added root after it was added
// must not move the scan outside the starting places.
func TestScanRejectsLinkSwappedAboveAppRoot(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("needs symbolic links")
	}
	svc, home, outside := browseFixture(t)
	albums := filepath.Join(home, "Music", "Albums")
	added, err := svc.addRoot(t.Context(), albums, config.Music)
	if err != nil {
		t.Fatal(err)
	}
	completedScan(t, svc, latestScan(t, svc).Id)
	putSyntheticFile(t, outside, "Albums/private.mp3", "synthetic audio")
	if err := os.Rename(filepath.Join(home, "Music"), filepath.Join(home, "Moved")); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(home, "Music")); err != nil {
		t.Fatal(err)
	}
	scan := rescan(t, svc)
	if scan.FailedRoots != 1 || scan.Added != 0 {
		t.Fatalf("scan through swapped link = %+v", scan)
	}
	if count, err := svc.store.trackCount(t.Context(), added.id); err != nil || count != 0 {
		t.Fatalf("tracks from outside = %d, %v", count, err)
	}
	if rootAvailable(added) {
		t.Fatal("a root behind a swapped link is reported available")
	}
}
