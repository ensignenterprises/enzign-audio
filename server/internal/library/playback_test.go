package library

import (
	"context"
	"errors"
	"io"
	"os"
	"runtime"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func TestStartupScanRefreshesLegacyPlaybackRow(t *testing.T) {
	db := testDatabase(t)
	storage := store{db: db}
	dir := t.TempDir()
	configured := []config.LibraryRoot{{Path: dir, Kind: config.Music}}
	roots, err := storage.configure(t.Context(), configured)
	if err != nil {
		t.Fatal(err)
	}
	const relative = "fixture.mp3"
	const synthetic = "synthetic audio data"
	filename := putSyntheticFile(t, dir, relative, synthetic)
	info, err := os.Stat(filename)
	if err != nil {
		t.Fatal(err)
	}
	generation, err := storage.nextGeneration(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	if err := storage.applyBatch(t.Context(), roots[0], generation, []fileChange{{file: indexedFile{
		path: relative, fileStamp: stampFile(info),
	}}}); err != nil {
		t.Fatal(err)
	}
	rows, err := storage.batchFiles(t.Context(), roots[0].id, []candidate{{path: relative, info: info}})
	if err != nil || rows[relative].id == "" {
		t.Fatalf("legacy track is missing: %v", err)
	}
	id := rows[relative].id
	legacy := Service{store: storage}
	if got, err := legacy.OpenTrack(t.Context(), id); !errors.Is(err, ErrPlaybackChanged) {
		if got.File != nil {
			_ = got.File.Close()
		}
		t.Fatalf("legacy track returned %v, want a rescan error", err)
	}

	service := newTestService(t, db, configured, probeFileFunc(func(context.Context, *os.File) (probe.Result, error) {
		return probe.Result{Container: "mp3", Codec: "mp3"}, nil
	}))
	scan := completedScan(t, service, latestScan(t, service).Id)
	if scan.State != apigen.Completed || scan.Updated != 1 || scan.Added != 0 {
		t.Fatalf("startup did not refresh the legacy track: %+v", scan)
	}
	track, err := service.OpenTrack(t.Context(), id)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = track.File.Close() }()
	data, err := io.ReadAll(track.File)
	if err != nil || string(data) != synthetic || track.Container != "mp3" || track.Codec != "mp3" {
		t.Fatalf("unexpected playback file: %v", err)
	}
}

func TestPlaybackRejectsInPlaceEditWithOriginalSizeAndMtime(t *testing.T) {
	dir := t.TempDir()
	path := putSyntheticFile(t, dir, "edition.mp3", "First")
	stamp := time.Unix(1700000000, 0)
	if err := os.Chtimes(path, stamp, stamp); err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if changeTime(info) == 0 && runtime.GOOS != "windows" {
		t.Skip("filesystem change token unavailable on this platform")
	}
	service := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}},
		probeFileFunc(func(context.Context, *os.File) (probe.Result, error) {
			return probe.Result{Container: "mp3", Codec: "mp3", Tags: probe.Tags{Title: "First"}}, nil
		}))
	completedScan(t, service, latestScan(t, service).Id)
	track, err := service.OpenTrack(t.Context(), libraryHit(t, service, "First").Id)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = track.File.Close() }()

	buf := make([]byte, 3)
	if n, err := track.File.Read(buf); n != 3 || err != nil || string(buf) != "Fir" {
		t.Fatalf("initial read = %q, %d, %v", buf, n, err)
	}
	putSyntheticFile(t, dir, "edition.mp3", "Ninth")
	if err := os.Chtimes(path, stamp, stamp); err != nil {
		t.Fatal(err)
	}
	if n, err := track.File.Read(buf); n != 0 || !errors.Is(err, ErrPlaybackChanged) {
		t.Fatalf("read after edit returned %d bytes, error %v", n, err)
	}
}
