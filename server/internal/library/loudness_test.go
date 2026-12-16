package library

import (
	"context"
	"os"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

type countingAnalyser struct {
	probeFileFunc
	calls int
}

func (a *countingAnalyser) MusicGain(context.Context, *os.File, probe.Result) *float64 {
	a.calls++
	db := -6.0
	return &db
}

func TestMusicGainReusedOnlyForUnchangedAudio(t *testing.T) {
	dir := t.TempDir()
	putSyntheticFile(t, dir, "song.mp3", "First")
	analyser := &countingAnalyser{probeFileFunc: syntheticTags}
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Kind: config.Music, Path: dir}}, analyser)
	check := func(id string, calls int) {
		t.Helper()
		scan := completedScan(t, svc, id)
		if scan.LevelledTracks == nil || *scan.LevelledTracks != 1 || analyser.calls != calls {
			t.Fatalf("scan %+v, got %d measurements, want %d", scan, analyser.calls, calls)
		}
	}
	check(latestScan(t, svc).Id, 1)
	full, err := svc.startScan(scanOptions{full: true})
	if err != nil {
		t.Fatal(err)
	}
	check(full.Id, 1)
	putSyntheticFile(t, dir, "song.mp3", "Second version")
	check(rescan(t, svc).Id, 2)
}
