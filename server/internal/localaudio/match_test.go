package localaudio

import (
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

func trackIndex(tracks []Track, id string) int {
	for i, t := range tracks {
		if t.ID == id {
			return i
		}
	}
	panic("no track " + id)
}

func TestPositionInAnotherBookIsNotCarried(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	h.tracks[trackIndex(h.tracks, "s2")].BookID = "other"
	p := plan(t, h, Options{People: []string{"Rain"}})
	for _, x := range p.People[0].Progress {
		if x.Target.Kind == TargetBook {
			t.Fatalf("a position in part 2 was carried into book %q with track %q", x.Target.ID, x.Target.TrackID)
		}
	}
	if len(p.People[0].Bookmarks) != 1 || p.People[0].Bookmarks[0].Target.TrackID != "s1" {
		t.Errorf("the bookmark in part 1 should stay: %+v", p.People[0].Bookmarks)
	}
}

func TestMountForAFolderInsideARootWins(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	stories := filepath.Join(t.TempDir(), "stories")
	if err := os.Rename(filepath.Join(h.library, "Stories"), stories); err != nil {
		t.Fatal(err)
	}
	for _, id := range []string{"s1", "s2"} {
		i := trackIndex(h.tracks, id)
		h.tracks[i].Path = filepath.Join(stories, "Book", filepath.Base(h.tracks[i].Path))
	}
	p := plan(t, h, Options{Mounts: []Mount{{From: "/media/Stories", To: stories}}})
	if p.Files[ByPath] != 3 {
		t.Errorf("path matches = %d, want 3 with the Stories mount", p.Files[ByPath])
	}
	var roots []string
	for _, r := range p.Roots {
		roots = append(roots, r.Line())
	}
	// The rest of /media now holds only music, so it is one folder.
	if want := []string{"music=" + h.library, "spoken=" + stories}; !reflect.DeepEqual(roots, want) {
		t.Errorf("suggested roots = %v, want %v", roots, want)
	}
}

func TestOneFileIndexedTwiceGoesToTheMatchingKind(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	dup := h.tracks[trackIndex(h.tracks, "s1")]
	dup.ID, dup.BookID, dup.AlbumID = "s1-as-music", "", "albX"
	h.tracks = append([]Track{dup}, h.tracks...)
	p := plan(t, h, Options{People: []string{"Rain"}})
	if got := p.People[0].Bookmarks; len(got) != 1 || got[0].Target.TrackID != "s1" {
		t.Errorf("bookmarks = %+v, want part 1's book track", got)
	}
}

func TestUnreadableCandidateBlocksAContentMatch(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	h.tracks = append(h.tracks, Track{ID: "ghost", Path: filepath.Join(h.library, "gone.flac"), AlbumID: "albZ", Size: 4})
	p := plan(t, h, Options{})
	if p.Files[ByContent] != 0 {
		t.Errorf("content matches = %d, want 0 while a same-size file can't be read", p.Files[ByContent])
	}
}

func TestSelectPeopleNeverMixesNamesBeyondASCII(t *testing.T) {
	accounts := []Account{{ID: "1", Name: "Straße"}, {ID: "2", Name: "Strasse"}, {ID: "3", Name: "Maple"}}
	for name, want := range map[string]string{"Strasse": "2", "Straße": "1", "maple": "3", " MAPLE ": "3"} {
		got, err := selectPeople(accounts, []string{name})
		if err != nil || len(got) != 1 || got[0].ID != want {
			t.Errorf("selectPeople(%q) = %+v, %v; want account %s", name, got, err, want)
		}
	}
	if _, err := selectPeople(accounts, []string{"STRASSE", "strasse"}); err != nil {
		t.Errorf("ASCII case should still match: %v", err)
	}
	if _, err := selectPeople(accounts, []string{"STRAẞE"}); !errors.Is(err, ErrUnknownPerson) {
		t.Errorf("non-ASCII case folding matched: %v", err)
	}
	got, _ := selectPeople(accounts, nil)
	if !reflect.DeepEqual(got, accounts) {
		t.Errorf("no names should select everyone, got %+v", got)
	}
}

func TestSuggestRoots(t *testing.T) {
	snap := &snapshot{
		Roots: []root{{ID: "m", Path: "/media", Kind: "auto"}, {ID: "s", Path: "/talk", Kind: "spoken"}},
		Assets: []asset{
			{RootID: "m", RelPath: "Artist A/Album/1.flac", MediaKind: "music"},
			{RootID: "m", RelPath: "Artist B/Album/1.flac", MediaKind: "music"},
			{RootID: "m", RelPath: "Artist B/Album/2.flac", MediaKind: "spoken"},
			{RootID: "s", RelPath: "Kids/one.mp3", MediaKind: "music"},
			{RootID: "s", RelPath: "Sermons/two.mp3", MediaKind: "spoken"},
		},
	}
	lines := func(mounts []Mount) []string {
		var out []string
		for _, r := range suggestRoots(snap, mounts) {
			out = append(out, r.Line())
		}
		return out
	}
	// Artist folders of one kind stay one music folder, not one per artist;
	// a root Local Audio was told is spoken stays spoken.
	if got, want := lines([]Mount{{From: "/media", To: "/lib"}, {From: "/talk", To: "/t"}}), []string{"music=/lib", "spoken=/t"}; !reflect.DeepEqual(got, want) {
		t.Errorf("uniform roots = %v, want %v", got, want)
	}
	// A nested mount inside a spoken root gets its own line.
	got := lines([]Mount{{From: "/media", To: "/lib"}, {From: "/talk", To: "/t"}, {From: "/talk/Kids", To: "/kids"}})
	if want := []string{"spoken=/kids", "music=/lib", "spoken=/t"}; !reflect.DeepEqual(got, want) {
		t.Errorf("nested mount = %v, want %v", got, want)
	}
}
