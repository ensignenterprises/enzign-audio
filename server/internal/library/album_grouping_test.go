package library

import (
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// A compilation folder often tags each track with its own artist and leaves
// the album artist empty. Those tracks are still one album.
func TestFolderAlbumWithDifferentArtistsStaysTogether(t *testing.T) {
	storage := store{db: testDatabase(t)}
	ctx := t.Context()
	roots, err := storage.configure(ctx, []config.LibraryRoot{{Path: t.TempDir(), Kind: config.Music}})
	if err != nil {
		t.Fatal(err)
	}
	track := func(path, title, artist, album string, number int) fileChange {
		return fileChange{file: indexedFile{path: path, Result: probe.Result{
			Tags: probe.Tags{Title: title, Artist: artist, Album: album, Track: number},
		}}}
	}
	changes := []fileChange{
		track("Mixtape/01.mp3", "Opening", "Artist One", "Shared Mixtape", 1),
		track("Mixtape/02.mp3", "Middle", "Artist Two", "Shared Mixtape", 2),
		track("Mixtape/03.mp3", "Bridge", "Artist Three", "shared mixtape", 3),
		track("Mixtape/04.mp3", "Closing", "Artist One", "Shared Mixtape", 4),
		// The same album name in another folder is a different album.
		track("Elsewhere/01.mp3", "Elsewhere", "Artist Two", "Shared Mixtape", 1),
		// Disc folders of one album stay together.
		track("Double/CD1/01.mp3", "Side A", "Artist Five", "Double Album", 1),
		track("Double/Disc 2/01.mp3", "Side B", "Artist Five", "Double Album", 1),
		// A solo album keeps its own artist.
		track("Solo/01.mp3", "Alone", "Artist Four", "Solo Record", 1),
	}
	if err := storage.applyBatch(ctx, roots[0], 1, changes); err != nil {
		t.Fatal(err)
	}

	albums, err := storage.albums(ctx, page{limit: 10})
	if err != nil || len(albums) != 4 {
		t.Fatalf("albums = %+v, %v", albums, err)
	}
	counts := map[int]int{}
	for _, album := range albums {
		counts[album.TrackCount]++
		switch album.TrackCount {
		case 4:
			if album.Title != "Shared Mixtape" || album.Artist == nil || *album.Artist != variousArtists {
				t.Fatalf("compilation = %+v", album)
			}
			detail, err := storage.album(ctx, album.Id)
			if err != nil || len(detail.Tracks) != 4 || detail.Tracks[0].Title != "Opening" || detail.Tracks[3].Title != "Closing" {
				t.Fatalf("compilation tracks = %+v, %v", detail, err)
			}
		case 2:
			if album.Title != "Double Album" || album.Artist == nil || *album.Artist != "Artist Five" {
				t.Fatalf("multi-disc album = %+v", album)
			}
		case 1:
			if album.Artist == nil || (*album.Artist != "Artist Two" && *album.Artist != "Artist Four") {
				t.Fatalf("single-artist album = %+v", album)
			}
		}
	}
	if counts[4] != 1 || counts[2] != 1 || counts[1] != 2 {
		t.Fatalf("album sizes = %v", counts)
	}
}
