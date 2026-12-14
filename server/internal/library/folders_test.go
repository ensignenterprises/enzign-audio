package library

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// browseFixture builds one starting place with visible, hidden and linked
// folders, plus a sibling folder outside it.
func browseFixture(t *testing.T) (svc *Service, home, outside string) {
	t.Helper()
	base, err := filepath.EvalSymlinks(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	home, outside = filepath.Join(base, "home"), filepath.Join(base, "outside")
	for _, dir := range []string{"Music/Albums", "Books", ".cache", "Empty"} {
		if err := os.MkdirAll(filepath.Join(home, dir), 0o750); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.MkdirAll(filepath.Join(outside, "Secret"), 0o750); err != nil {
		t.Fatal(err)
	}
	putSyntheticFile(t, home, "notes.txt", "not a folder")
	putSyntheticFile(t, home, "Music/song.mp3", "not a folder")
	if runtime.GOOS != "windows" {
		for name, target := range map[string]string{"Linked": filepath.Join(home, "Books"), "Escape": outside} {
			if err := os.Symlink(target, filepath.Join(home, name)); err != nil {
				t.Fatal(err)
			}
		}
	}
	svc = newTestService(t, testDatabase(t), nil, probeFileFunc(syntheticTags))
	svc.places = func() []place {
		return []place{{name: "Home", path: home}, {name: "Missing", path: filepath.Join(base, "missing")}, {name: "Relative", path: "home"}}
	}
	return svc, home, outside
}

func folderNames(list apigen.ServerFolderList) []string {
	names := make([]string, len(list.Folders))
	for i, f := range list.Folders {
		names[i] = f.Name
	}
	return names
}

func TestBrowseListsOnlyVisibleFoldersInsidePlaces(t *testing.T) {
	svc, home, _ := browseFixture(t)
	start, err := svc.browse("")
	if err != nil || len(start.Folders) != 1 || start.Folders[0].Path != home || start.Path != nil {
		t.Fatalf("starting places = %+v, %v", start, err)
	}

	list, err := svc.browse(home)
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"Books", "Empty", "Music"}
	if runtime.GOOS != "windows" {
		// The link to Books is listed by its resolved path; the escape is not.
		want = []string{"Books", "Empty", "Linked", "Music"}
	}
	if got := folderNames(list); !slices.Equal(got, want) {
		t.Fatalf("folders = %v, want %v", got, want)
	}
	if list.Parent != nil || *list.Path != home || list.Truncated {
		t.Fatalf("listing = %+v", list)
	}
	for _, f := range list.Folders {
		if f.Name == "Linked" && f.Path != filepath.Join(home, "Books") {
			t.Fatalf("link path = %q", f.Path)
		}
	}

	music, err := svc.browse(filepath.Join(home, "Music"))
	if err != nil || !slices.Equal(folderNames(music), []string{"Albums"}) || music.Parent == nil || *music.Parent != home {
		t.Fatalf("music = %+v, %v", music, err)
	}
}

func TestBrowseRejectsPathsOutsidePlaces(t *testing.T) {
	svc, home, outside := browseFixture(t)
	cases := map[string]error{
		"":                                   nil, // starting places
		"Music":                              errFolderPath,
		"relative/../path":                   errFolderPath,
		home + "\x00":                        errFolderPath,
		outside:                              errFolderNotFound,
		filepath.Join(outside, "Secret"):     errFolderNotFound,
		filepath.Join(home, "..", "outside"): errFolderNotFound,
		filepath.Join(home, "notes.txt"):     errFolderNotFound,
		filepath.Join(home, "missing"):       errFolderNotFound,
		filepath.Join(home, ".cache"):        errFolderNotFound,
		filepath.Join(home, "Music", "..", ".cache"): errFolderNotFound,
	}
	if runtime.GOOS != "windows" {
		cases[filepath.Join(home, "Escape")] = errFolderNotFound
		cases[filepath.Join(home, "Escape", "Secret")] = errFolderNotFound
	}
	for path, want := range cases {
		if _, err := svc.browse(path); !errors.Is(err, want) && (want != nil || err != nil) {
			t.Errorf("browse(%q) = %v, want %v", path, err, want)
		}
	}
}

func TestBrowseReportsUnreadableFolder(t *testing.T) {
	if runtime.GOOS == "windows" || os.Geteuid() == 0 {
		t.Skip("needs POSIX permissions and a non-root user")
	}
	svc, home, _ := browseFixture(t)
	locked := filepath.Join(home, "Locked")
	if err := os.Mkdir(locked, 0o000); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chmod(locked, 0o700) }) //nolint:gosec // restore for cleanup
	if _, err := svc.browse(locked); !errors.Is(err, errFolderUnreadable) {
		t.Fatalf("browse locked = %v", err)
	}
	if _, err := svc.addRoot(t.Context(), locked, "music"); !errors.Is(err, errFolderUnreadable) {
		t.Fatalf("add locked = %v", err)
	}
}

func TestBrowseTruncatesLargeFolders(t *testing.T) {
	svc, home, _ := browseFixture(t)
	big := filepath.Join(home, "Big")
	for i := range maxFolders + 1 {
		if err := os.MkdirAll(filepath.Join(big, fmt.Sprintf("Folder %04d", i)), 0o750); err != nil {
			t.Fatal(err)
		}
	}
	list, err := svc.browse(big)
	if err != nil || len(list.Folders) != maxFolders || !list.Truncated {
		t.Fatalf("big folder: %d folders, truncated %v, %v", len(list.Folders), list.Truncated, err)
	}
}

func TestHiddenFoldersCannotBeAdded(t *testing.T) {
	svc, home, _ := browseFixture(t)
	if _, err := svc.addRoot(t.Context(), filepath.Join(home, ".cache"), "music"); !errors.Is(err, errFolderNotFound) {
		t.Fatalf("add hidden folder = %v", err)
	}
}

// A container mounts media at a folder outside the default places, such as
// /library; the folder holding each start-up root becomes a starting place.
func TestStartupRootParentsAreStartingPlaces(t *testing.T) {
	base, err := filepath.EvalSymlinks(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	share := filepath.Join(base, "share")
	music, books := filepath.Join(share, "music"), filepath.Join(share, "books")
	for _, dir := range []string{music, books} {
		if err := os.MkdirAll(dir, 0o750); err != nil {
			t.Fatal(err)
		}
	}
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Path: music, Kind: config.Music}}, probeFileFunc(syntheticTags))
	svc.places = func() []place { return nil }
	start, err := svc.browse("")
	if err != nil || len(start.Folders) != 1 || start.Folders[0].Path != share || start.Folders[0].Name != "share" {
		t.Fatalf("starting places = %+v, %v", start, err)
	}
	if list, err := svc.browse(share); err != nil || !slices.Equal(folderNames(list), []string{"books", "music"}) {
		t.Fatalf("share = %+v, %v", list, err)
	}
	if _, err := svc.addRoot(t.Context(), books, config.Spoken); err != nil {
		t.Fatalf("add beside start-up root: %v", err)
	}
	if _, err := svc.browse(base); !errors.Is(err, errFolderNotFound) {
		t.Fatalf("above the share = %v", err)
	}
}

func TestManagedPlacesNeverOfferFilesystemRoot(t *testing.T) {
	top := filepath.Join(string(filepath.Separator), "music")
	if runtime.GOOS == "windows" {
		top = `C:\music`
	}
	nested := filepath.Join(top, "albums")
	got := managedPlaces([]root{
		{LibraryRoot: config.LibraryRoot{Path: top}, managed: true},
		{LibraryRoot: config.LibraryRoot{Path: nested}, managed: true},
		{LibraryRoot: config.LibraryRoot{Path: filepath.Join(top, "app")}},
	})
	if len(got) != 2 || got[0].path != top || got[1].path != top {
		t.Fatalf("places = %+v", got)
	}
}

func TestDefaultPlacesIncludeContainerLibrary(t *testing.T) {
	if runtime.GOOS != "linux" {
		t.Skip("Linux places")
	}
	if !slices.ContainsFunc(defaultPlaces(), func(p place) bool { return p.path == "/library" }) {
		t.Fatal("/library is not a starting place")
	}
}
