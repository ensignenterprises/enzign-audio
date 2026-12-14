package localaudio

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

func plan(t *testing.T, h household, opts Options) Plan {
	t.Helper()
	src, err := OpenSource(context.Background(), h.db, t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = src.Close() }()
	opts.Mounts = append(opts.Mounts, Mount{From: "/media", To: h.library})
	p, err := Build(context.Background(), src, h.tracks, opts)
	if err != nil {
		t.Fatal(err)
	}
	return p
}

func TestBuildCarriesEachPersonsData(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	before, _ := os.ReadFile(h.db)
	p := plan(t, h, Options{})

	if got := []string{p.Accounts[0].Name, p.Accounts[1].Name}; len(p.Accounts) != 2 || !reflect.DeepEqual(got, []string{"Rain", "Mom"}) {
		t.Fatalf("accounts = %+v, want Rain and Mom without the guest", p.Accounts)
	}
	if want := map[Method]int{ByPath: 3, ByContent: 1, ByTags: 1}; !reflect.DeepEqual(p.Files, want) {
		t.Errorf("files by method = %v, want %v", p.Files, want)
	}
	rain := p.People[0]
	wantFav := []Favorite{
		{Target{Kind: TargetTrack, ID: "t1"}, 10},
		{Target{Kind: TargetAlbum, ID: "albA"}, 11},
		{Target{Kind: TargetBook, ID: "bk"}, 12},
	}
	if !reflect.DeepEqual(rain.Favorites, wantFav) {
		t.Errorf("favorites = %+v, want %+v", rain.Favorites, wantFav)
	}
	wantList := []Playlist{{Name: "=Road", CreatedAtMS: 20, UpdatedAtMS: 21,
		Items: []Target{{Kind: TargetTrack, ID: "t2"}, {Kind: TargetTrack, ID: "t1"}}}}
	if !reflect.DeepEqual(rain.Playlists, wantList) {
		t.Errorf("playlists = %+v, want %+v", rain.Playlists, wantList)
	}
	wantProgress := []Progress{
		{Target: Target{Kind: TargetBook, ID: "bk", TrackID: "s2", OffsetMS: 500}, PositionMS: 1500, DurationMS: 2000, Rate: 1.25, UpdatedAtMS: 30},
		{Target: Target{Kind: TargetTrack, ID: "t3", TrackID: "t3", OffsetMS: 80000}, PositionMS: 80000, DurationMS: 80000, Rate: 1, Finished: true, Hidden: true, UpdatedAtMS: 31, FinishedAtMS: 31},
	}
	if !reflect.DeepEqual(rain.Progress, wantProgress) {
		t.Errorf("progress = %+v, want %+v", rain.Progress, wantProgress)
	}
	wantMark := []Bookmark{{Target: Target{Kind: TargetBook, ID: "bk", TrackID: "s1", OffsetMS: 250}, Label: "Start", CreatedAtMS: 40}}
	if !reflect.DeepEqual(rain.Bookmarks, wantMark) {
		t.Errorf("bookmarks = %+v, want %+v", rain.Bookmarks, wantMark)
	}
	if mom := p.People[1]; len(mom.Recents) != 1 || mom.Recents[0].Target.ID != "t1" || mom.Recents[0].PlayedAtMS != 50 {
		t.Errorf("Mom's recents = %+v", mom.Recents)
	}

	var reasons []string
	for _, u := range p.Unmatched {
		reasons = append(reasons, u.What+"/"+u.MediaID+"/"+u.RelPath)
	}
	wantMiss := []string{"favorite/ar1/", "favorite/rec4/Music/Gone/y.mp3", "playlist =Road/rec4/Music/Gone/y.mp3"}
	if !reflect.DeepEqual(reasons, wantMiss) {
		t.Errorf("unmatched = %v, want %v", reasons, wantMiss)
	}
	wantRoots := []string{"music=" + filepath.Join(h.library, "Music"), "spoken=" + filepath.Join(h.library, "Stories")}
	var roots []string
	for _, r := range p.Roots {
		roots = append(roots, r.Line())
	}
	if !reflect.DeepEqual(roots, wantRoots) {
		t.Errorf("roots = %v, want %v", roots, wantRoots)
	}
	if after, _ := os.ReadFile(h.db); !bytes.Equal(before, after) {
		t.Error("planning changed Local Audio's database")
	}
}

func TestBuildSelectsPeople(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	p := plan(t, h, Options{People: []string{" mom ", "MOM"}})
	if len(p.People) != 1 || p.People[0].Account.Name != "Mom" || p.People[0].Account.Admin {
		t.Fatalf("people = %+v, want only Mom as a member", p.People)
	}

	src, err := OpenSource(context.Background(), h.db, t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = src.Close() }()
	for _, name := range []string{"Dad", "guest-7"} {
		if _, err := Build(context.Background(), src, h.tracks, Options{People: []string{name}}); !errors.Is(err, ErrUnknownPerson) {
			t.Errorf("People=%q: err = %v, want ErrUnknownPerson", name, err)
		}
	}
}

func TestOpenSourceRefusesUnknownSchemas(t *testing.T) {
	for _, version := range []int{minSchemaVersion - 1, SchemaVersion + 1} {
		h := newHousehold(t, version)
		if _, err := OpenSource(context.Background(), h.db, t.TempDir()); !errors.Is(err, ErrSchema) {
			t.Errorf("schema %d: err = %v, want ErrSchema", version, err)
		}
	}
	if _, err := OpenSource(context.Background(), filepath.Join(t.TempDir(), "missing.db"), t.TempDir()); err == nil {
		t.Error("opened a missing database")
	}
}

func TestReports(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	p := plan(t, h, Options{People: []string{"Rain"}})
	var out strings.Builder
	if err := WriteSummary(&out, p); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"Rain (admin)  -> carried over", "Mom (member)\n", "Files matched: 5 of 6",
		"Rain: 3 favorites, 1 playlists (2 items), 2 progress, 1 bookmarks, 0 recents", "Not carried over: 3 items"} {
		if !strings.Contains(out.String(), want) {
			t.Errorf("summary lacks %q:\n%s", want, out.String())
		}
	}
	if strings.Contains(out.String(), "Gone") || strings.Contains(out.String(), "Why") {
		t.Error("summary shows a path or title; those belong in the private report")
	}

	path := filepath.Join(t.TempDir(), "unmatched.csv")
	items := append(p.Unmatched, Unmatched{Person: "Rain", What: "favorite", Title: `=HYPERLINK("x")`, RelPath: "-a.mp3"})
	if err := WriteUnmatched(path, items); err != nil {
		t.Fatal(err)
	}
	data, _ := os.ReadFile(path)
	if !strings.Contains(string(data), `'=HYPERLINK`) || !strings.Contains(string(data), "'-a.mp3") || !strings.Contains(string(data), "playlist =Road,") {
		t.Errorf("a formula-like cell was not neutralised:\n%s", data)
	}
	if info, _ := os.Stat(path); info.Mode().Perm() != 0o600 {
		t.Errorf("report mode = %v, want 0600", info.Mode().Perm())
	}
}

func TestMapPathUsesTheLongestMount(t *testing.T) {
	mounts := []Mount{{From: "/media", To: "/lib"}, {From: "/media/Music/Stories", To: "/stories"}, {From: "/med", To: "/wrong"}}
	for in, want := range map[string]string{
		"/media":                    "/lib",
		"/media/Music":              "/lib/Music",
		"/media/Music/Stories/Kids": "/stories/Kids",
		"/stories":                  "/stories",
		"/mediaX":                   "/mediaX",
	} {
		if got := mapPath(in, mounts); got != filepath.FromSlash(want) {
			t.Errorf("mapPath(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestBuildReportsPositionsInWholeAlbums(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	h.exec(t, `INSERT INTO playback_progress (user_id, media_kind, media_item_id, position_ms, duration_ms, state, playback_rate, hidden, updated_at_ms)
		VALUES ('u2', 'release', 'rel1', 5, 10, 'in_progress', 1, 0, 60);
		INSERT INTO bookmark (id, user_id, media_kind, media_item_id, position_ms, created_at_ms) VALUES ('b2', 'u2', 'release', 'rel1', 5, 61)`)
	p := plan(t, h, Options{People: []string{"Mom"}})
	if mom := p.People[0]; len(mom.Progress) != 0 || len(mom.Bookmarks) != 0 {
		t.Errorf("album position carried over: %+v", mom)
	}
	var reasons []string
	for _, u := range p.Unmatched {
		reasons = append(reasons, u.What+"/"+u.MediaID+"/"+u.Reason)
	}
	want := []string{"progress/rel1/a position in a whole album is not carried over", "bookmark/rel1/a position in a whole album is not carried over"}
	if !reflect.DeepEqual(reasons, want) {
		t.Errorf("unmatched = %v, want %v", reasons, want)
	}
}
