package library

import (
	"context"
	"errors"
	"io"
	"os"
	"testing"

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
