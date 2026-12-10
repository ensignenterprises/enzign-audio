package library

import (
	"context"
	"encoding/binary"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

func TestRenamesKeepTrackAlbumAndSingleFileBookIDs(t *testing.T) {
	requireUnixIdentity(t)
	music, spoken := t.TempDir(), t.TempDir()
	song := putSyntheticFile(t, music, "Original/track.flac", "Song")
	story := putSyntheticFile(t, spoken, "story.m4b", "Story")
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
		{Kind: config.Music, Path: music}, {Kind: config.Spoken, Path: spoken},
	}, probeFileFunc(syntheticTags))
	if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 2 {
		t.Fatalf("initial scan = %+v", initial)
	}
	firstSong, firstStory := libraryHit(t, svc, "Song"), libraryHit(t, svc, "Story")

	if err := os.Rename(filepath.Dir(song), filepath.Join(music, "Renamed Album")); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(story, filepath.Join(spoken, "Story.m4b")); err != nil {
		t.Fatal(err)
	}
	scan := rescan(t, svc)
	if scan.State != apigen.Completed || scan.Updated != 2 || scan.Removed != 0 || scan.Added != 0 {
		t.Fatalf("rename scan = %+v", scan)
	}
	afterSong, afterStory := libraryHit(t, svc, "Song"), libraryHit(t, svc, "Story")
	assertSameCollectionIDs(t, firstSong, afterSong)
	assertSameCollectionIDs(t, firstStory, afterStory)
	if afterSong.Collection != "Renamed Album" {
		t.Fatalf("renamed album = %+v", afterSong)
	}
}

func TestCrossRootRenamesKeepIDs(t *testing.T) {
	requireUnixIdentity(t)
	for _, destinationFirst := range []bool{false, true} {
		name := "source first"
		if destinationFirst {
			name = "destination first"
		}
		t.Run(name, func(t *testing.T) {
			music, nextMusic, spoken, nextSpoken := t.TempDir(), t.TempDir(), t.TempDir(), t.TempDir()
			song := putSyntheticFile(t, music, "Old/track.flac", "Song")
			story := putSyntheticFile(t, spoken, "story.m4b", "Story")
			putSyntheticFile(t, music, "Other/song.flac", "Remain")
			putSyntheticFile(t, spoken, "other.m4b", "Other")
			first := []config.LibraryRoot{{Kind: config.Music, Path: music}, {Kind: config.Spoken, Path: spoken}}
			second := []config.LibraryRoot{{Kind: config.Music, Path: nextMusic}, {Kind: config.Spoken, Path: nextSpoken}}
			if destinationFirst {
				first, second = second, first
			}
			svc := newTestService(t, testDatabase(t), append(first, second...), probeFileFunc(syntheticTags))
			if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 4 {
				t.Fatalf("initial scan = %+v", initial)
			}
			firstSong, firstStory := libraryHit(t, svc, "Song"), libraryHit(t, svc, "Story")

			if err := os.Mkdir(filepath.Join(nextMusic, "New"), 0o750); err != nil {
				t.Fatal(err)
			}
			if err := os.Rename(song, filepath.Join(nextMusic, "New", "renamed.flac")); err != nil {
				t.Fatal(err)
			}
			if err := os.Rename(story, filepath.Join(nextSpoken, "renamed.m4b")); err != nil {
				t.Fatal(err)
			}
			scan := rescan(t, svc)
			if scan.State != apigen.Completed || scan.Updated != 2 || scan.Unchanged != 2 || scan.Removed != 0 || scan.Added != 0 {
				t.Fatalf("move scan = %+v", scan)
			}
			assertSameCollectionIDs(t, firstSong, libraryHit(t, svc, "Song"))
			assertSameCollectionIDs(t, firstStory, libraryHit(t, svc, "Story"))
		})
	}
}

func TestCopyBeforeCrossRootRenameDoesNotClaimTrackID(t *testing.T) {
	requireUnixIdentity(t)
	for _, test := range []struct {
		name           string
		replaceOldPath bool
		added          int
	}{
		{name: "source path vacated", added: 1},
		{name: "source path reused", replaceOldPath: true, added: 2},
	} {
		t.Run(test.name, func(t *testing.T) {
			source, copyRoot, destination := t.TempDir(), t.TempDir(), t.TempDir()
			original := putSyntheticFile(t, source, "original.m4b", "Story")
			putSyntheticFile(t, source, "kept.m4b", "Kept")
			svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
				{Path: source, Kind: config.Spoken}, {Path: copyRoot, Kind: config.Spoken}, {Path: destination, Kind: config.Spoken},
			}, probeFileFunc(syntheticTags))
			completedScan(t, svc, latestScan(t, svc).Id)
			first := libraryHit(t, svc, "Story")

			putSyntheticFile(t, copyRoot, "copied.m4b", "Story")
			if err := os.Rename(original, filepath.Join(destination, "renamed.m4b")); err != nil {
				t.Fatal(err)
			}
			if test.replaceOldPath {
				putSyntheticFile(t, source, "original.m4b", "Replacement")
			}

			scan := rescan(t, svc)
			if scan.State != apigen.Completed || scan.Added != test.added || scan.Updated != 1 || scan.Removed != 0 {
				t.Fatalf("move scan = %+v", scan)
			}
			copied := trackIDAt(t, svc, copyRoot, "copied.m4b")
			renamed := trackIDAt(t, svc, destination, "renamed.m4b")
			if copied == first.Id || renamed != first.Id {
				t.Fatalf("original track %s, copied %s, renamed %s", first.Id, copied, renamed)
			}
		})
	}
}

func TestEqualWAVSamplesDoNotMatchAcrossInodes(t *testing.T) {
	requireUnixIdentity(t)
	source, destination := t.TempDir(), t.TempDir()
	putSyntheticFile(t, source, "kept.m4b", "Kept")
	first := testWAV(1)
	second := testWAV(2)
	original := putSyntheticFile(t, source, "first.wav", string(first))
	svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
		{Path: source, Kind: config.Music}, {Path: destination, Kind: config.Music},
	}, probeFileFunc(func(_ context.Context, file *os.File) (probe.Result, error) {
		if filepath.Ext(file.Name()) != ".wav" {
			return probe.Result{Tags: probe.Tags{Title: "Kept"}}, nil
		}
		var center [1]byte
		_, err := file.ReadAt(center[:], int64(len(first)/2))
		title := "First"
		if center[0] == 2 {
			title = "Second"
		}
		return probe.Result{Tags: probe.Tags{Title: title}}, err
	}))
	completedScan(t, svc, latestScan(t, svc).Id)
	originalID := libraryHit(t, svc, "First").Id

	putSyntheticFile(t, destination, "second.wav", string(second))
	if err := os.Remove(original); err != nil {
		t.Fatal(err)
	}
	scan := rescan(t, svc)
	if scan.State != apigen.Completed || scan.Added != 1 || scan.Removed != 1 || libraryHit(t, svc, "Second").Id == originalID {
		t.Fatalf("distinct WAV files matched: %+v", scan)
	}
}

func testWAV(center byte) []byte {
	const sampleSize = 3 * 64 * 1024
	data := make([]byte, 44+sampleSize)
	copy(data, "RIFF")
	binary.LittleEndian.PutUint32(data[4:], uint32(len(data)-8))
	copy(data[8:], "WAVEfmt ")
	binary.LittleEndian.PutUint32(data[16:], 16)
	binary.LittleEndian.PutUint16(data[20:], 1) // PCM
	binary.LittleEndian.PutUint16(data[22:], 1) // mono
	binary.LittleEndian.PutUint32(data[24:], 8000)
	binary.LittleEndian.PutUint32(data[28:], 8000)
	binary.LittleEndian.PutUint16(data[32:], 1)
	binary.LittleEndian.PutUint16(data[34:], 8)
	copy(data[36:], "data")
	binary.LittleEndian.PutUint32(data[40:], sampleSize)
	data[len(data)/2] = center
	return data
}

func TestProbeFailureDuringCrossRootMovePreservesCatalog(t *testing.T) {
	for _, toolError := range []error{probe.ErrFFprobeMissing, errors.New("ffprobe could not open input")} {
		t.Run(toolError.Error(), func(t *testing.T) {
			source, destination := t.TempDir(), t.TempDir()
			origin := putSyntheticFile(t, source, "story.m4b", "Story")
			stale := putSyntheticFile(t, source, "stale.m4b", "Stale")
			putSyntheticFile(t, source, "kept.m4b", "Kept")
			svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
				{Path: source, Kind: config.Spoken}, {Path: destination, Kind: config.Spoken},
			}, probeFileFunc(syntheticTags))
			completedScan(t, svc, latestScan(t, svc).Id)
			first := libraryHit(t, svc, "Story")
			if errors.Is(toolError, probe.ErrFFprobeMissing) {
				svc.prober = probe.Prober{Path: filepath.Join(t.TempDir(), "missing-ffprobe")}
			} else {
				svc.prober = probeFileFunc(func(context.Context, *os.File) (probe.Result, error) {
					return probe.Result{}, toolError
				})
			}
			if err := os.Rename(origin, filepath.Join(destination, "renamed.m4b")); err != nil {
				t.Fatal(err)
			}
			if err := os.Remove(stale); err != nil {
				t.Fatal(err)
			}
			failed := rescan(t, svc)
			if failed.State != apigen.Failed || failed.FailedRoots != 1 || failed.Removed != 0 {
				t.Fatalf("failed move scan = %+v", failed)
			}
			assertSameCollectionIDs(t, first, libraryHit(t, svc, "Story"))
			libraryHit(t, svc, "Stale")
		})
	}
}

func trackIDAt(t *testing.T, svc *Service, path, filename string) string {
	t.Helper()
	info, err := os.Stat(filepath.Join(path, filename))
	if err != nil {
		t.Fatal(err)
	}
	for _, root := range svc.roots {
		if root.Path != path {
			continue
		}
		files, err := svc.store.batchFiles(t.Context(), root.id, []candidate{{filename, info}})
		if err != nil || files[filename].id == "" {
			t.Fatalf("catalog row for %s: %v, %v", filename, files, err)
		}
		return files[filename].id
	}
	t.Fatalf("unknown root %s", path)
	return ""
}

func requireUnixIdentity(t *testing.T) {
	t.Helper()
	if runtime.GOOS == "windows" {
		t.Skip("track moves require filesystem identity")
	}
}

func assertSameCollectionIDs(t *testing.T, before, after apigen.LibrarySearchHit) {
	t.Helper()
	if before.Id != after.Id || pointerValue(before.AlbumId) != pointerValue(after.AlbumId) ||
		pointerValue(before.BookId) != pointerValue(after.BookId) {
		t.Fatalf("IDs changed: before = %+v, after = %+v", before, after)
	}
}

func pointerValue(p *string) string {
	if p == nil {
		return ""
	}
	return *p
}
