package library

import (
	"slices"
	"testing"
)

func TestMusicFoldersExcludeFilename(t *testing.T) {
	if got := musicFolders("track.mp3"); got == nil || len(got) != 0 {
		t.Fatalf("root track: %v", got)
	}
	if got := musicFolders("Live/2025/1.flac"); !slices.Equal(got, []string{"Live", "2025"}) {
		t.Fatalf("folder names: %v", got)
	}
}
