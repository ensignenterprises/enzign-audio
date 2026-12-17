package app

import (
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

func TestTrackWaveform(t *testing.T) {
	for _, tool := range []string{"ffmpeg", "ffprobe"} {
		if _, err := exec.LookPath(tool); err != nil {
			t.Skipf("%s unavailable", tool)
		}
	}
	root := t.TempDir()
	filename := filepath.Join(root, "lantern.wav")
	cmd := exec.CommandContext(t.Context(), "ffmpeg", "-v", "error", "-f", "lavfi", "-i",
		`aevalsrc=if(lt(t\,59)\,0\,0.5*sin(440*2*PI*t)):s=16000:d=65`, filename)
	if data, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("generate synthetic audio: %v\n%s", err, data)
	}
	app := newLibraryApp(t, []config.LibraryRoot{{Path: root, Kind: config.Music}})
	var scan apigen.LibraryScan
	headers := libraryRequest(t, app, http.MethodPost, APIBase+"/library/scans", http.StatusAccepted, &scan, root)
	waitLibraryScan(t, app, headers.Get("Location"), root)
	var hits apigen.LibrarySearchPage
	libraryRequest(t, app, http.MethodGet, APIBase+"/library/search?q=lantern", http.StatusOK, &hits, root)
	if len(hits.Items) != 1 {
		t.Fatalf("got %d tracks", len(hits.Items))
	}
	base := APIBase + "/library/tracks/" + hits.Items[0].Id + "/waveform?startMs="
	read := func(offset string, start int64, count int) []int {
		t.Helper()
		var wave apigen.TrackWaveform
		h := libraryRequest(t, app, http.MethodGet, base+offset, http.StatusOK, &wave, root)
		if h.Get("Cache-Control") != "private, no-store" || wave.StartMs != start || wave.IntervalMs != 50 || wave.Levels == nil || len(wave.Levels) != count {
			t.Fatalf("window %s: start %d interval %d count %d headers %v", offset, wave.StartMs, wave.IntervalMs, len(wave.Levels), h)
		}
		return wave.Levels
	}
	first := read("0", 0, 1240)
	second := read("60000", 58000, 140)
	if !slices.Equal(first[1160:], second[:80]) || second[19] != 0 || second[20] != 152 {
		t.Fatalf("wrong overlap or levels: %v", second[:25])
	}
	read("120000", 118000, 0)
	for _, offset := range []string{"-60000", "1", "9223372036854720000"} {
		assertMediaProblem(t, mediaRequest(t, app, http.MethodGet, base+offset, nil, http.StatusBadRequest), http.StatusBadRequest)
	}
	mediaRequest(t, app, http.MethodGet, APIBase+"/library/tracks/missing/waveform?startMs=0", nil, http.StatusNotFound)
	// Hide FFmpeg after scanning. A playback-only installation can still serve the original.
	t.Setenv("PATH", t.TempDir())
	var problem apigen.Problem
	libraryRequest(t, app, http.MethodGet, base+"0", http.StatusServiceUnavailable, &problem, root)
	if problem.Status != http.StatusServiceUnavailable || problem.Detail != nil {
		t.Fatalf("unexpected analysis failure: %+v", problem)
	}
	mediaRequest(t, app, http.MethodHead, hits.Items[0].MediaUrl, nil, http.StatusOK)
	if err := os.WriteFile(filename, []byte("changed"), 0600); err != nil {
		t.Fatal(err)
	}
	mediaRequest(t, app, http.MethodGet, base+"0", nil, http.StatusConflict)
}
