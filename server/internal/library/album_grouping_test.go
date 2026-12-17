package library

import (
	"context"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"sync/atomic"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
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
		// Artist names that differ only in case are one artist, and an
		// untagged first track doesn't hide the album's artist.
		track("Accents/01.mp3", "Intro", "", "Accents", 1),
		track("Accents/02.mp3", "Upper", "BJÖRK TEST", "Accents", 2),
		track("Accents/03.mp3", "Lower", "Björk Test", "Accents", 3),
		// Disc folders of one album stay together.
		track("Double/CD1/01.mp3", "Side A", "Artist Five", "Double Album", 1),
		track("Double/Disc 2/01.mp3", "Side B", "Artist Five", "Double Album", 1),
		// A solo album keeps its own artist.
		track("Solo/01.mp3", "Alone", "Artist Four", "Solo Record", 1),
	}
	if err := storage.applyBatch(ctx, roots[0], 1, changes); err != nil {
		t.Fatal(err)
	}

	albums, err := storage.browse().Albums(ctx, 10, 0)
	if err != nil || len(albums) != 5 {
		t.Fatalf("albums = %+v, %v", albums, err)
	}
	counts := map[int]int{}
	for _, album := range albums {
		counts[album.TrackCount]++
		switch album.TrackCount {
		case 4:
			if album.Title != "Shared Mixtape" || album.Artist == nil || *album.Artist != "Various Artists" {
				t.Fatalf("compilation = %+v", album)
			}
			detail, err := storage.browse().Album(ctx, album.Id)
			if err != nil || len(detail.Tracks) != 4 || detail.Tracks[0].Title != "Opening" || detail.Tracks[3].Title != "Closing" {
				t.Fatalf("compilation tracks = %+v, %v", detail, err)
			}
		case 3:
			if album.Title != "Accents" || album.Artist == nil || *album.Artist != "BJÖRK TEST" {
				t.Fatalf("case-variant artist album = %+v", album)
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
	if counts[4] != 1 || counts[3] != 1 || counts[2] != 1 || counts[1] != 2 {
		t.Fatalf("album sizes = %v", counts)
	}
}

// An upgraded library holds albums split by the old grouping. The migration
// flags music tracks; the next incremental scan must merge them while every
// track keeps its ID and stays playable until then.
func TestFlaggedTracksRegroupOnIncrementalScan(t *testing.T) {
	dir := t.TempDir()
	for name, artist := range map[string]string{"01.mp3": "Artist One", "02.mp3": "Artist Two", "03.mp3": "Artist Three"} {
		putSyntheticFile(t, dir, "Mixtape/"+name, artist)
	}
	var probes atomic.Int32
	prober := probeFileFunc(func(_ context.Context, file *os.File) (probe.Result, error) {
		probes.Add(1)
		data, err := io.ReadAll(file)
		if err != nil {
			return probe.Result{}, err
		}
		return probe.Result{Container: "mp3", Codec: "mp3",
			Tags: probe.Tags{Title: filepath.Base(file.Name()), Artist: string(data), Album: "Shared Mixtape"}}, nil
	})
	database := testDatabase(t)
	svc := newTestService(t, database, []config.LibraryRoot{{Kind: config.Music, Path: dir}}, prober)
	completedScan(t, svc, latestScan(t, svc).Id)
	ctx := t.Context()
	trackIDs := func() []string {
		t.Helper()
		ids, err := db.QueryRows(ctx, database, func(row db.Scanner) (id string, err error) {
			return id, row.Scan(&id)
		}, `SELECT id FROM library_tracks ORDER BY relative_path`)
		if err != nil || len(ids) != 3 {
			t.Fatalf("tracks = %v, %v", ids, err)
		}
		return ids
	}
	before := trackIDs()

	// Recreate the old split: one album row per track, then flag the tracks
	// as migration 00007 does.
	for i, id := range before {
		legacy := "legacy-" + strconv.Itoa(i)
		if _, err := database.ExecContext(ctx, `INSERT INTO library_albums (id, group_key) VALUES (?, ?)`, legacy, legacy); err != nil {
			t.Fatal(err)
		}
		if _, err := database.ExecContext(ctx, `UPDATE library_tracks SET album_id = ?, needs_reprobe = 1 WHERE id = ?`, legacy, id); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := database.ExecContext(ctx, `DELETE FROM library_albums WHERE id NOT GLOB 'legacy-*'`); err != nil {
		t.Fatal(err)
	}
	playback, err := svc.OpenTrack(ctx, before[0])
	if err != nil {
		t.Fatalf("flagged track is not playable: %v", err)
	}
	_ = playback.File.Close()

	probes.Store(0)
	scan, err := svc.startScan(scanOptions{})
	if err != nil {
		t.Fatal(err)
	}
	completedScan(t, svc, scan.Id)
	if probes.Load() != 3 {
		t.Fatalf("re-read %d flagged tracks, want 3", probes.Load())
	}
	albums, err := svc.store.browse().Albums(ctx, 10, 0)
	if err != nil || len(albums) != 1 || albums[0].TrackCount != 3 || albums[0].Artist == nil || *albums[0].Artist != "Various Artists" {
		t.Fatalf("albums after regroup = %+v, %v", albums, err)
	}
	if after := trackIDs(); !slices.Equal(before, after) {
		t.Fatalf("track IDs changed: %v -> %v", before, after)
	}
	var legacy, flagged int
	if err := database.QueryRowContext(ctx, `SELECT
		(SELECT count(*) FROM library_albums WHERE id GLOB 'legacy-*'),
		(SELECT count(*) FROM library_tracks WHERE needs_reprobe = 1)`).Scan(&legacy, &flagged); err != nil || legacy != 0 || flagged != 0 {
		t.Fatalf("leftover legacy albums %d, flagged tracks %d, %v", legacy, flagged, err)
	}

	probes.Store(0)
	scan, err = svc.startScan(scanOptions{})
	if err != nil {
		t.Fatal(err)
	}
	completedScan(t, svc, scan.Id)
	if probes.Load() != 0 {
		t.Fatalf("re-read %d tracks after regrouping, want 0", probes.Load())
	}
}
