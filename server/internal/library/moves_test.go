package library

import (
	"os"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

func TestRenamesKeepTrackAlbumAndSingleFileBookIDs(t *testing.T) {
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

func TestCrossRootMovesKeepIDsWithNewInodes(t *testing.T) {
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

			// Copy before unlinking to give each destination a different inode.
			putSyntheticFile(t, nextMusic, "New/renamed.flac", "Song")
			putSyntheticFile(t, nextSpoken, "renamed.m4b", "Story")
			for _, old := range []string{song, story} {
				if err := os.Remove(old); err != nil {
					t.Fatal(err)
				}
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

func TestEmptyRootRequiresFileIdentityToMatchMove(t *testing.T) {
	for _, rename := range []bool{false, true} {
		name := "copy"
		if rename {
			name = "rename"
		}
		t.Run(name, func(t *testing.T) {
			src, dst := t.TempDir(), t.TempDir()
			origin := putSyntheticFile(t, src, "story.m4b", "Story")
			if rename {
				info, err := os.Stat(origin)
				if err != nil {
					t.Fatal(err)
				}
				if identity, _ := changeToken(info); identity == "" {
					t.Skip("file identity unavailable on this platform")
				}
			}
			svc := newTestService(t, testDatabase(t), []config.LibraryRoot{
				{Kind: config.Spoken, Path: src}, {Kind: config.Spoken, Path: dst},
			}, probeFileFunc(syntheticTags))
			if initial := completedScan(t, svc, latestScan(t, svc).Id); initial.Added != 1 {
				t.Fatalf("initial scan = %+v", initial)
			}
			first := libraryHit(t, svc, "Story")

			if rename {
				if err := os.Rename(origin, filepath.Join(dst, "other.m4b")); err != nil {
					t.Fatal(err)
				}
			} else {
				putSyntheticFile(t, dst, "other.m4b", "Story")
				if err := os.Rename(origin, filepath.Join(src, ".unavailable.m4b")); err != nil {
					t.Fatal(err)
				}
			}
			scan := rescan(t, svc)
			if scan.State != apigen.Failed || scan.UnavailableRoots == nil || *scan.UnavailableRoots != 1 || scan.Removed != 0 {
				t.Fatalf("empty source scan = %+v", scan)
			}
			if rename {
				assertSameCollectionIDs(t, first, libraryHit(t, svc, "Story"))
				return
			}
			hits, err := svc.store.search(t.Context(), "Story", page{limit: 10})
			if err != nil || len(hits) != 2 || (hits[0].Id != first.Id && hits[1].Id != first.Id) {
				t.Fatalf("empty source should keep its original entry: %+v, %v", hits, err)
			}
		})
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
