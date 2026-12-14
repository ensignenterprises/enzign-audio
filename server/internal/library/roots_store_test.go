package library

import (
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

type rootSummary struct {
	path    string
	kind    config.LibraryKind
	managed bool
}

func summarize(roots []root) []rootSummary {
	out := make([]rootSummary, len(roots))
	for i, r := range roots {
		out[i] = rootSummary{r.Path, r.Kind, r.managed}
	}
	return out
}

func TestConfigureMergesStartupAndAppRoots(t *testing.T) {
	ctx := t.Context()
	storage := store{db: testDatabase(t)}
	music, books, added, other := t.TempDir(), t.TempDir(), t.TempDir(), t.TempDir()
	startup := []config.LibraryRoot{{Path: music, Kind: config.Music}, {Path: books, Kind: config.Spoken}}
	if _, err := storage.configure(ctx, startup); err != nil {
		t.Fatal(err)
	}
	app, err := storage.addRoot(ctx, config.LibraryRoot{Path: added, Kind: config.Spoken})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := storage.addRoot(ctx, config.LibraryRoot{Path: other, Kind: config.Music}); err != nil {
		t.Fatal(err)
	}
	if err := storage.applyBatch(ctx, app, 1, []fileChange{{file: indexedFile{path: "part.mp3"}}}); err != nil {
		t.Fatal(err)
	}

	// A restart with fewer start-up roots drops only the managed root.
	roots, err := storage.configure(ctx, startup[:1])
	if err != nil {
		t.Fatal(err)
	}
	want := []rootSummary{{music, config.Music, true}, {added, config.Spoken, false}, {other, config.Music, false}}
	if got := summarize(roots); !slices.Equal(got, want) {
		t.Fatalf("roots after restart = %+v, want %+v", got, want)
	}
	if roots[1].id != app.id {
		t.Fatalf("app root id changed: %q, want %q", roots[1].id, app.id)
	}
	if count, err := storage.trackCount(ctx, app.id); err != nil || count != 1 {
		t.Fatalf("app root tracks = %d, %v", count, err)
	}

	// A start-up root for an app-added path takes it over; the same kind
	// keeps the catalog, a different kind replaces it.
	roots, err = storage.configure(ctx, []config.LibraryRoot{
		{Path: music, Kind: config.Music}, {Path: added, Kind: config.Spoken}, {Path: other, Kind: config.Spoken},
	})
	if err != nil {
		t.Fatal(err)
	}
	want = []rootSummary{{music, config.Music, true}, {added, config.Spoken, true}, {other, config.Spoken, true}}
	if got := summarize(roots); !slices.Equal(got, want) {
		t.Fatalf("roots after takeover = %+v, want %+v", got, want)
	}
	if roots[1].id != app.id {
		t.Fatal("takeover with the same kind replaced the root")
	}

	// Once managed, a path leaves with the start-up settings.
	roots, err = storage.configure(ctx, nil)
	if err != nil || len(roots) != 0 {
		t.Fatalf("roots without settings = %+v, %v", summarize(roots), err)
	}
}

func TestRemoveRootOnlyRemovesAppRoots(t *testing.T) {
	ctx := t.Context()
	storage := store{db: testDatabase(t)}
	roots, err := storage.configure(ctx, []config.LibraryRoot{{Path: t.TempDir(), Kind: config.Music}})
	if err != nil {
		t.Fatal(err)
	}
	if err := storage.removeRoot(ctx, roots[0].id); !errors.Is(err, errNotFound) {
		t.Fatalf("removing a managed root: %v", err)
	}
	added, err := storage.addRoot(ctx, config.LibraryRoot{Path: t.TempDir(), Kind: config.Music})
	if err != nil {
		t.Fatal(err)
	}
	song := indexedFile{path: "song.mp3"}
	song.Tags.Album = "Test Album"
	if err := storage.applyBatch(ctx, added, 1, []fileChange{{file: song}}); err != nil {
		t.Fatal(err)
	}
	if err := storage.removeRoot(ctx, added.id); err != nil {
		t.Fatal(err)
	}
	var tracks, albums int
	if err := storage.db.QueryRowContext(ctx, `SELECT (SELECT count(*) FROM library_tracks), (SELECT count(*) FROM library_albums)`).
		Scan(&tracks, &albums); err != nil || tracks != 0 || albums != 0 {
		t.Fatalf("after removal: %d tracks, %d albums, %v", tracks, albums, err)
	}
}

func TestStartupRootDropsOverlappingAppRoots(t *testing.T) {
	ctx := t.Context()
	storage := store{db: testDatabase(t)}
	parent := t.TempDir()
	child, around := filepath.Join(parent, "Albums"), filepath.Dir(parent)
	for _, path := range []string{child, around} {
		if _, err := storage.addRoot(ctx, config.LibraryRoot{Path: path, Kind: config.Music}); err != nil {
			t.Fatal(err)
		}
	}
	other := t.TempDir()
	if _, err := storage.addRoot(ctx, config.LibraryRoot{Path: other, Kind: config.Music}); err != nil {
		t.Fatal(err)
	}
	roots, err := storage.configure(ctx, []config.LibraryRoot{{Path: parent, Kind: config.Music}})
	if err != nil {
		t.Fatal(err)
	}
	// child sits inside the start-up root and around contains it; both go.
	want := []rootSummary{{parent, config.Music, true}, {other, config.Music, false}}
	if got := summarize(roots); !slices.Equal(got, want) {
		t.Fatalf("roots = %+v, want %+v", got, want)
	}
}

func TestSymlinkedStartupRootDropsAppRootInside(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("needs symbolic links")
	}
	ctx := t.Context()
	storage := store{db: testDatabase(t)}
	target, err := filepath.EvalSymlinks(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	albums := filepath.Join(target, "Albums")
	if err := os.Mkdir(albums, 0o750); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(t.TempDir(), "music")
	if err := os.Symlink(target, link); err != nil {
		t.Fatal(err)
	}
	if _, err := storage.addRoot(ctx, config.LibraryRoot{Path: albums, Kind: config.Music}); err != nil {
		t.Fatal(err)
	}
	roots, err := storage.configure(ctx, []config.LibraryRoot{{Path: link, Kind: config.Music}})
	if err != nil {
		t.Fatal(err)
	}
	if got := summarize(roots); !slices.Equal(got, []rootSummary{{link, config.Music, true}}) {
		t.Fatalf("roots = %+v", got)
	}
}
