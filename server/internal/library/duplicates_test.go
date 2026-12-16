package library

import (
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

func TestDuplicateReportIncludesCopiesInDifferentFolders(t *testing.T) {
	dir := t.TempDir()
	first := putSyntheticFile(t, dir, "one/song.mp3", "recording")
	second := putSyntheticFile(t, dir, "two/renamed.mp3", "recording")
	putSyntheticFile(t, dir, "one/unique.mp3", "something else")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{{Path: dir, Kind: config.Music}}, probeFileFunc(syntheticTags))
	completedScan(t, svc, latestScan(t, svc).Id)
	seen := map[string]bool{}
	for offset := range 2 {
		report, err := svc.duplicateReport(t.Context(), page{limit: 1, offset: offset})
		if err != nil || len(report.Items) != 1 || (report.NextOffset != nil) != (offset == 0) {
			t.Fatalf("page %d: %+v %v", offset, report, err)
		}
		item := report.Items[0]
		if item.SizeBytes != 9 || item.DurationMs != 1000 || item.TrackId == "" {
			t.Fatalf("bad entry %+v", item)
		}
		seen[item.Path] = true
	}
	if !seen[first] || !seen[second] {
		t.Fatal("expected both paths")
	}
}
