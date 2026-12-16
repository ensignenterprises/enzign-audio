package localaudio

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// fakeProfiles stands in for internal/profiles: it creates a profile per
// lower-cased name, reusing one that exists and never demoting it.
type fakeProfiles struct{ fail string }

func (f fakeProfiles) Ensure(ctx context.Context, tx *db.Tx, name string, admin bool, createdAtMS int64) (string, bool, bool, error) {
	if name == f.fail {
		return "", false, false, errors.New("boom")
	}
	key := strings.ToLower(name)
	var id, role string
	if err := tx.QueryRowContext(ctx, `SELECT id, role FROM profiles WHERE name_key = ?`, key).Scan(&id, &role); err == nil {
		return id, role == "admin" || admin, false, nil
	}
	role = "member"
	if admin {
		role = "admin"
	}
	_, err := tx.ExecContext(ctx, `INSERT INTO profiles (id, display_name, name_key, role, created_at_ms, updated_at_ms)
		VALUES (?, ?, ?, ?, ?, ?)`, "p-"+key, name, key, role, createdAtMS, createdAtMS)
	return "p-" + key, admin, true, err
}

func serverDB(t *testing.T) *db.DB {
	t.Helper()
	database, err := db.Open(filepath.Join(t.TempDir(), "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	return database
}

var fixtureLibrary = Library{
	AlbumTracks: map[string][]string{"albA": {"t1", "t2"}, "albB": {"t3"}},
	BookTracks:  map[string][]string{"bk": {"s1", "s2"}},
	Durations:   map[string]int64{"t1": 60000, "t2": 70000, "t3": 81500, "s1": 1000, "s2": 1000},
}

func writeOpts(t *testing.T) WriteOptions {
	return WriteOptions{Profiles: fakeProfiles{}, Library: fixtureLibrary, MaxPlaylistItems: 5000, MaxRecents: 200,
		BookmarksPath: filepath.Join(t.TempDir(), "bookmarks.json")}
}

// rows returns a query's rows as strings joined by "|".
func rows(t *testing.T, database *db.DB, query string, args ...any) []string {
	t.Helper()
	r, err := database.QueryContext(context.Background(), `SELECT `+query, args...)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = r.Close() }()
	cols, _ := r.Columns()
	var out []string
	for r.Next() {
		vals := make([]any, len(cols))
		ptrs := make([]any, len(cols))
		for i := range vals {
			ptrs[i] = &vals[i]
		}
		if err := r.Scan(ptrs...); err != nil {
			t.Fatal(err)
		}
		parts := make([]string, len(vals))
		for i, v := range vals {
			b, _ := json.Marshal(v)
			parts[i] = strings.Trim(string(b), `"`)
		}
		out = append(out, strings.Join(parts, "|"))
	}
	return out
}

func TestWriteStoresEachPersonsData(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	p := plan(t, h, Options{})
	database := serverDB(t)
	opts := writeOpts(t)
	written, err := Write(context.Background(), database, p, opts)
	if err != nil {
		t.Fatal(err)
	}
	want := []Written{
		{Name: "Rain", ProfileID: "p-rain", Admin: true, SourceAdmin: true, Created: true, Favorites: 3, Playlists: 1, PlaylistTracks: 2, Progress: 2, Bookmarks: 1},
		{Name: "Mom", ProfileID: "p-mom", Created: true, Recents: 1},
	}
	if !reflect.DeepEqual(written, want) {
		t.Fatalf("written = %+v\nwant %+v", written, want)
	}
	checks := map[string][]string{
		`profile_id, book_id, track_id, position_ms, label, note, updated_at_ms FROM spoken_bookmarks`: {"p-rain|bk|s1|250|Start||40"},
		`profile_id, kind, item_id, created_at_ms FROM favorites ORDER BY created_at_ms`: {
			"p-rain|track|t1|10", "p-rain|album|albA|11", "p-rain|book|bk|12"},
		`p.profile_id, p.name, i.position, i.track_id FROM playlist_items i JOIN playlists p ON p.id = i.playlist_id ORDER BY i.position`: {
			"p-rain|=Road|0|t2", "p-rain|=Road|1|t1"},
		`kind, item_id, track_id, position_ms, duration_ms, playback_rate, finished_at_ms, hidden, updated_at_ms FROM progress ORDER BY kind`: {
			"book|bk|s2|500|1000|1.25|null|0|30", "track|t3|t3|80000|81500|1|31|1|31"},
		`profile_id, kind, item_id, played_at_ms FROM recents`: {"p-mom|track|t1|50"},
	}
	for q, want := range checks {
		if got := rows(t, database, q); !reflect.DeepEqual(got, want) {
			t.Errorf("%s\n got %v\nwant %v", q, got, want)
		}
	}
	data, err := os.ReadFile(opts.BookmarksPath)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(data), `"profile_id": "p-rain"`) || !strings.Contains(string(data), `"track_id": "s1"`) ||
		!strings.Contains(string(data), `"offset_ms": 250`) || !strings.Contains(string(data), `"label": "Start"`) {
		t.Errorf("bookmarks.json = %s", data)
	}
	if info, _ := os.Stat(opts.BookmarksPath); info.Mode().Perm() != 0o600 {
		t.Errorf("bookmarks mode = %v, want 0600", info.Mode().Perm())
	}
	if found, err := Imported(context.Background(), database); err != nil || !found {
		t.Errorf("Imported = %v, %v; want true", found, err)
	}
}

func TestWriteRefusesASecondRunUnlessReplacing(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	p := plan(t, h, Options{})
	database := serverDB(t)
	if _, err := Write(context.Background(), database, p, writeOpts(t)); err != nil {
		t.Fatal(err)
	}
	all := `(SELECT count(*) FROM spoken_bookmarks), (SELECT count(*) FROM favorites), (SELECT count(*) FROM playlists), (SELECT count(*) FROM playlist_items),
		(SELECT count(*) FROM progress), (SELECT count(*) FROM recents), (SELECT count(*) FROM profiles)`
	before := rows(t, database, all)
	if _, err := Write(context.Background(), database, p, writeOpts(t)); !errors.Is(err, ErrAlreadyImported) {
		t.Fatalf("second run: err = %v, want ErrAlreadyImported", err)
	}
	opts := writeOpts(t)
	opts.Replace = true
	if _, err := Write(context.Background(), database, p, opts); err != nil {
		t.Fatalf("replace: %v", err)
	}
	if after := rows(t, database, all); !reflect.DeepEqual(after, before) {
		t.Errorf("after -replace counts = %v, want %v (nothing doubled)", after, before)
	}
}

func TestWriteIsAllOrNothing(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	p := plan(t, h, Options{})
	database := serverDB(t)
	opts := writeOpts(t)
	opts.Profiles = fakeProfiles{fail: "Mom"}
	if _, err := Write(context.Background(), database, p, opts); err == nil {
		t.Fatal("Write succeeded with a failing profile")
	}
	got := rows(t, database, `(SELECT count(*) FROM profiles) + (SELECT count(*) FROM favorites) + (SELECT count(*) FROM playlists)
		+ (SELECT count(*) FROM spoken_bookmarks) + (SELECT count(*) FROM progress) + (SELECT count(*) FROM recents) + (SELECT count(*) FROM server_meta WHERE key = ?)`, markerKey)
	if !reflect.DeepEqual(got, []string{"0"}) {
		t.Errorf("rows left after a failed import = %v, want 0", got)
	}
}

func TestWriteExpandsCollectionsAndKeepsLimits(t *testing.T) {
	person := Person{
		Account: Account{Name: "Kid"},
		Playlists: []Playlist{{Name: "  Mix\x07 " + strings.Repeat("x", 120), CreatedAtMS: 5, UpdatedAtMS: 6, Items: []Target{
			{Kind: TargetBook, ID: "bk"}, {Kind: TargetTrack, ID: "t3"}, {Kind: TargetAlbum, ID: "albA"}, {Kind: TargetAlbum, ID: "missing"},
		}}},
		Progress: []Progress{
			{Target: Target{Kind: TargetTrack, ID: "t1"}, PositionMS: 5, Rate: 0, UpdatedAtMS: 1},
			{Target: Target{Kind: TargetTrack, ID: "t1"}, PositionMS: 9, Rate: 10, UpdatedAtMS: 2},
			{Target: Target{Kind: TargetBook, ID: "bk"}, PositionMS: 5, UpdatedAtMS: 3}, // no part: skipped
		},
		Recents: []Recent{{Target{Kind: TargetTrack, ID: "t1"}, 1}, {Target{Kind: TargetTrack, ID: "t1"}, 7}, {Target{Kind: TargetAlbum, ID: "albA"}, 3}},
	}
	opts := writeOpts(t)
	opts.MaxPlaylistItems, opts.MaxRecents = 4, 1
	database := serverDB(t)
	// An admin must exist before a member is created; the household has one.
	admin := Person{Account: Account{Name: "Rain", Admin: true}}
	written, err := Write(context.Background(), database, Plan{People: []Person{person, admin}}, opts)
	if err != nil {
		t.Fatal(err)
	}
	if written[0].Name != "Rain" || written[1].Dropped != 2 || written[1].PlaylistTracks != 4 || written[1].Progress != 1 || written[1].Recents != 1 {
		t.Errorf("written = %+v, want admins first, 1 track and 1 recent dropped", written)
	}
	name := "Mix  " + strings.Repeat("x", 95)
	checks := map[string][]string{
		`name FROM playlists`:                               {name},
		`track_id FROM playlist_items ORDER BY position`:    {"s1", "s2", "t3", "t1"},
		`item_id, position_ms, playback_rate FROM progress`: {"t1|9|4"},
		`kind, item_id, played_at_ms FROM recents`:          {"track|t1|7"},
	}
	for q, want := range checks {
		if got := rows(t, database, q); !reflect.DeepEqual(got, want) {
			t.Errorf("%s\n got %v\nwant %v", q, got, want)
		}
	}
}

func TestWriteRefusesTwoAccountsForOneProfile(t *testing.T) {
	people := []Person{{Account: Account{Name: "Rain", Admin: true}}, {Account: Account{Name: "RAIN"}}}
	_, err := Write(context.Background(), serverDB(t), Plan{People: people}, writeOpts(t))
	if !errors.Is(err, ErrSameProfile) {
		t.Fatalf("err = %v, want ErrSameProfile", err)
	}
}

func TestPlaylistName(t *testing.T) {
	for in, want := range map[string]string{"Road": "Road", " \t ": "Playlist", "a\nb": "a b", "\xff": "�"} {
		if got := playlistName(in); got != want {
			t.Errorf("playlistName(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestWriteReplaceRemovesOnlyImportedRows(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	p := plan(t, h, Options{})
	database := serverDB(t)
	// Rain already uses this server as its owner: an own playlist, a favorite
	// the import also carries, a newer position and a recent.
	if _, err := database.Exec(`
INSERT INTO profiles (id, display_name, name_key, role, created_at_ms, updated_at_ms) VALUES ('p-rain', 'Rain', 'rain', 'admin', 1, 1);
INSERT INTO playlists (id, profile_id, name, created_at_ms, updated_at_ms) VALUES ('own', 'p-rain', 'Mine', 1, 1);
INSERT INTO favorites (profile_id, kind, item_id, created_at_ms) VALUES ('p-rain', 'track', 't1', 99);
INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms, updated_at_ms) VALUES ('p-rain', 'track', 't3', 't3', 7, 1000);
INSERT INTO recents (profile_id, kind, item_id, played_at_ms) VALUES ('p-rain', 'track', 't2', 5)`); err != nil {
		t.Fatal(err)
	}
	written, err := Write(context.Background(), database, p, writeOpts(t))
	if err != nil {
		t.Fatal(err)
	}
	if w := written[0]; w.Created || w.Progress != 1 || w.Dropped != 1 {
		t.Errorf("Rain = %+v, want the existing profile, the newer own position kept and counted as left out", w)
	}
	opts := writeOpts(t)
	opts.Replace = true
	if _, err := Write(context.Background(), database, p, opts); err != nil {
		t.Fatal(err)
	}
	checks := map[string][]string{
		`id FROM playlists WHERE profile_id = 'p-rain' AND id = 'own'`:          {"own"},
		`created_at_ms FROM favorites WHERE item_id = 't1'`:                     {"99"},
		`position_ms FROM progress WHERE item_id = 't3'`:                        {"7"},
		`played_at_ms FROM recents WHERE profile_id = 'p-rain'`:                 {"5"},
		`count(*) FROM playlists WHERE profile_id = 'p-rain'`:                   {"2"},
		`count(*) FROM favorites WHERE profile_id = 'p-rain'`:                   {"3"},
		`count(*) FROM progress WHERE profile_id = 'p-rain' AND item_id = 'bk'`: {"1"},
	}
	for q, want := range checks {
		if got := rows(t, database, q); !reflect.DeepEqual(got, want) {
			t.Errorf("after -replace: %s\n got %v\nwant %v", q, got, want)
		}
	}

	narrower := plan(t, h, Options{People: []string{"Rain"}})
	if _, err := Write(context.Background(), database, narrower, opts); !errors.Is(err, ErrReplaceNarrower) {
		t.Errorf("replace without Mom: err = %v, want ErrReplaceNarrower", err)
	}
	if got := rows(t, database, `count(*) FROM recents WHERE profile_id = 'p-mom'`); !reflect.DeepEqual(got, []string{"1"}) {
		t.Errorf("a refused replace changed Mom's recents: %v", got)
	}
}

func TestWriteKeepsAnExistingAdmin(t *testing.T) {
	database := serverDB(t)
	if _, err := database.Exec(`INSERT INTO profiles (id, display_name, name_key, role, created_at_ms, updated_at_ms)
		VALUES ('p-mom', 'Mom', 'mom', 'admin', 1, 1)`); err != nil {
		t.Fatal(err)
	}
	written, err := Write(context.Background(), database, Plan{People: []Person{{Account: Account{Name: "Mom"}}}}, writeOpts(t))
	if err != nil {
		t.Fatal(err)
	}
	if w := written[0]; !w.Admin || w.SourceAdmin || w.Created {
		t.Errorf("Mom = %+v, want reported as the admin she already is", w)
	}
}

func TestWriteExportsTrackBookmarksOnlyAfterCommit(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	h.exec(t, `INSERT INTO bookmark (id, user_id, media_kind, media_item_id, position_ms, label, created_at_ms)
		VALUES ('b9', 'u1', 'recording', 'rec1', 45000, 'Chorus', 41)`)
	p := plan(t, h, Options{})

	failing := writeOpts(t)
	failing.Profiles = fakeProfiles{fail: "Mom"}
	if _, err := Write(context.Background(), serverDB(t), p, failing); err == nil {
		t.Fatal("Write succeeded with a failing profile")
	}
	if matches, _ := filepath.Glob(failing.BookmarksPath + "*"); len(matches) != 0 {
		t.Errorf("a failed import left %v", matches)
	}

	opts := writeOpts(t)
	if _, err := Write(context.Background(), serverDB(t), p, opts); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(opts.BookmarksPath)
	if err != nil {
		t.Fatal(err)
	}
	var export struct{ Bookmarks []exportedBookmark }
	if err := json.Unmarshal(data, &export); err != nil {
		t.Fatal(err)
	}
	want := exportedBookmark{Profile: "Rain", ProfileID: "p-rain", Kind: TargetTrack, ItemID: "t1", TrackID: "t1", OffsetMS: 45000, Label: "Chorus", CreatedAtMS: 41}
	if !slices.Contains(export.Bookmarks, want) {
		t.Errorf("bookmarks = %+v, want %+v among them", export.Bookmarks, want)
	}
}

func TestWriteNeverPushesOutExistingRecents(t *testing.T) {
	database := serverDB(t)
	if _, err := database.Exec(`
INSERT INTO profiles (id, display_name, name_key, role, created_at_ms, updated_at_ms) VALUES ('p-rain', 'Rain', 'rain', 'admin', 1, 1);
INSERT INTO recents (profile_id, kind, item_id, played_at_ms) VALUES ('p-rain', 'track', 'old1', 1), ('p-rain', 'track', 'old2', 2)`); err != nil {
		t.Fatal(err)
	}
	opts := writeOpts(t)
	opts.MaxRecents = 2
	person := Person{Account: Account{Name: "Rain", Admin: true}, Recents: []Recent{
		{Target{Kind: TargetTrack, ID: "new"}, 100}, {Target{Kind: TargetTrack, ID: "old1"}, 50},
	}}
	written, err := Write(context.Background(), database, Plan{People: []Person{person}}, opts)
	if err != nil {
		t.Fatal(err)
	}
	if w := written[0]; w.Recents != 1 || w.Dropped != 1 {
		t.Errorf("written = %+v, want old1 updated and the new recent left out", w)
	}
	want := []string{"old1|50", "old2|2"}
	if got := rows(t, database, `item_id, played_at_ms FROM recents ORDER BY item_id`); !reflect.DeepEqual(got, want) {
		t.Errorf("recents = %v, want %v", got, want)
	}
}

func TestWriteBookmarkStagingFailures(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	p := plan(t, h, Options{})

	// A staging file from an earlier run is left alone.
	opts := writeOpts(t)
	sentinel := opts.BookmarksPath + ".partial"
	if err := os.WriteFile(sentinel, []byte("earlier"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := Write(context.Background(), serverDB(t), p, opts); err == nil {
		t.Error("Write overwrote an earlier staging file")
	}
	if data, _ := os.ReadFile(sentinel); string(data) != "earlier" {
		t.Errorf("staging file = %q, want the earlier one kept", data)
	}

	// A failure after staging removes the staged export.
	database := serverDB(t)
	if _, err := database.Exec(`CREATE TRIGGER no_marker BEFORE INSERT ON server_meta
		BEGIN SELECT RAISE(ABORT, 'disk full'); END`); err != nil {
		t.Fatal(err)
	}
	opts = writeOpts(t)
	if _, err := Write(context.Background(), database, p, opts); err == nil || !strings.Contains(err.Error(), "disk full") {
		t.Fatalf("err = %v, want the marker failure", err)
	}
	if matches, _ := filepath.Glob(opts.BookmarksPath + "*"); len(matches) != 0 {
		t.Errorf("a failed import left %v", matches)
	}
	if got := rows(t, database, `count(*) FROM profiles`); !reflect.DeepEqual(got, []string{"0"}) {
		t.Errorf("profiles after a failed import = %v", got)
	}
}

func TestReplaceKeepsPersonalBookmarksAndEdits(t *testing.T) {
	p := plan(t, newHousehold(t, SchemaVersion), Options{})
	database := serverDB(t)
	opts := writeOpts(t)
	if _, err := Write(t.Context(), database, p, opts); err != nil {
		t.Fatal(err)
	}
	for _, stmt := range []string{
		`UPDATE spoken_bookmarks SET note='Edited', imported=0`,
		`INSERT INTO spoken_bookmarks VALUES ('p-rain','bk','new','s1',10,'','Personal',42,0)`,
	} {
		if _, err := database.ExecContext(t.Context(), stmt); err != nil {
			t.Fatal(err)
		}
	}
	opts.Replace = true
	if _, err := Write(t.Context(), database, p, opts); err != nil {
		t.Fatal(err)
	}
	if got := rows(t, database, `note FROM spoken_bookmarks ORDER BY note`); !reflect.DeepEqual(got, []string{"", "Edited", "Personal"}) {
		t.Fatalf("notes after replace = %v", got)
	}
	if bookmarkText("ééé", 2) != "éé" {
		t.Fatal("split a multibyte label")
	}
}
