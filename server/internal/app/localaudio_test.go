package app

import (
	"bytes"
	"crypto/sha256"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// TestImportLocalAudioEndToEnd scans synthetic media, imports a synthetic
// Local Audio household onto it as the import-local-audio command does, then
// starts the server and reads each person's data through the API.
func TestImportLocalAudioEndToEnd(t *testing.T) {
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is unavailable")
	}
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("ffmpeg is unavailable")
	}
	fixtures := t.TempDir()
	generate := exec.CommandContext(t.Context(), "go", "run", ".", "-out", fixtures)
	generate.Dir = "../../../tests/fixtures"
	if data, err := generate.CombinedOutput(); err != nil {
		t.Fatalf("generate fixtures: %v\n%s", err, data)
	}
	for from, to := range map[string]string{
		"tagged.mp3":   "Music/Album/one.mp3",
		"tagged.flac":  "Music/Album/two.flac",
		"chapters.m4b": "Spoken/Story/story.m4b",
	} {
		to = filepath.Join(fixtures, filepath.FromSlash(to))
		if err := os.MkdirAll(filepath.Dir(to), 0o750); err != nil {
			t.Fatal(err)
		}
		if err := os.Rename(filepath.Join(fixtures, from), to); err != nil {
			t.Fatal(err)
		}
	}
	cfg, err := config.Load([]string{"-data-dir", t.TempDir(), "-library", "music=" + filepath.Join(fixtures, "Music"),
		"-library", "spoken=" + filepath.Join(fixtures, "Spoken"), "-ffprobe", ffprobe, "-owner-name", "Rain"},
		func(string) string { return "" })
	if err != nil {
		t.Fatal(err)
	}
	cfg.Remote = false
	dataDir := t.TempDir()
	dbPath := filepath.Join(dataDir, "enzign-audio.db")
	start := func() *household {
		database, err := db.Open(dbPath)
		if err != nil {
			t.Fatal(err)
		}
		application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.MustParseAddrPort("127.0.0.1:8090"))
		if err != nil {
			t.Fatal(err)
		}
		return &household{t: t, app: application, db: database}
	}
	stop := func(h *household) {
		if err := errors.Join(h.app.Close(t.Context()), h.db.Close()); err != nil {
			t.Fatal(err)
		}
	}

	// The server's first start: create Rain as the owner and scan.
	h := start()
	var scan apigen.LibraryScan
	headers := libraryRequest(t, h.app, http.MethodPost, APIBase+"/library/scans", http.StatusAccepted, &scan, fixtures)
	if done := waitLibraryScan(t, h.app, headers.Get("Location"), fixtures); done.State != apigen.Completed {
		t.Fatalf("scan = %+v", done)
	}
	files, err := library.TrackFiles(t.Context(), h.db)
	if err != nil {
		t.Fatal(err)
	}
	albums, _, err := library.TrackOrder(t.Context(), h.db)
	if err != nil {
		t.Fatal(err)
	}
	byName := map[string]library.TrackFile{}
	for _, f := range files {
		byName[filepath.Base(f.Path)] = f
	}
	one, two, story := byName["one.mp3"], byName["two.flac"], byName["story.m4b"]
	if one.AlbumID == "" || story.BookID == "" || story.DurationMS < 2 {
		t.Fatalf("scanned library = %+v", files)
	}
	stop(h)

	// Local Audio saw the same files under /media.
	la := filepath.Join(t.TempDir(), "app.db")
	position := story.DurationMS / 2
	writeLocalAudio(t, la, fmt.Sprintf(`
INSERT INTO app_user (id, username, password_hash, password_salt, argon2_time, argon2_memory, argon2_threads, argon2_keylen, created_at_ms, role, theme) VALUES
 ('u1', 'Rain', x'00', x'00', 1, 1, 1, 32, 1, 'admin', 'warm'),
 ('u2', 'Mom', x'00', x'00', 1, 1, 1, 32, 2, 'listener', 'dark'),
 ('u3', 'guest-1', x'00', x'00', 1, 1, 1, 32, 3, 'guest', 'warm');
INSERT INTO library_root (id, name, path, mode, watch_mode, created_at_ms, kind) VALUES ('r1', 'Library', '/media', 'readonly', 'auto', 1, 'auto');
INSERT INTO asset (id, root_id, rel_path, size_bytes, mtime_ns, status, media_kind, duration_ms, created_at_ms, updated_at_ms) VALUES
 ('a1', 'r1', 'Music/Album/one.mp3', 1, 1, 'present', 'music', 1, 1, 1),
 ('a2', 'r1', 'Music/Album/two.flac', 1, 1, 'present', 'music', 1, 1, 1),
 ('p1', 'r1', 'Spoken/Story/story.m4b', 1, 1, 'present', 'spoken', %[1]d, 1, 1);
INSERT INTO recording (id, title, normalized_title, duration_ms, created_at_ms, updated_at_ms) VALUES
 ('rec1', 'One', 'one', 1, 1, 1), ('rec2', 'Two', 'two', 1, 1, 1);
INSERT INTO release_group (id, title, normalized_title, created_at_ms, updated_at_ms) VALUES ('rel1', 'Album', 'album', 1, 1);
INSERT INTO release_track (id, release_id, recording_id, ordinal) VALUES ('rt1', 'rel1', 'rec1', 1), ('rt2', 'rel1', 'rec2', 2);
INSERT INTO recording_asset (recording_id, asset_id, relationship, preferred) VALUES ('rec1', 'a1', 'primary', 1), ('rec2', 'a2', 'primary', 1);
INSERT INTO spoken_work (id, title, normalized_title, created_at_ms, updated_at_ms) VALUES ('w1', 'Story', 'story', 1, 1);
INSERT INTO spoken_edition (id, work_id, duration_ms, created_at_ms, updated_at_ms) VALUES ('ed1', 'w1', %[1]d, 1, 1);
INSERT INTO edition_asset (id, edition_id, asset_id, ordinal, global_start_ms, global_end_ms, asset_start_ms, asset_end_ms) VALUES
 ('e1', 'ed1', 'p1', 1, 0, %[1]d, 0, %[1]d);
INSERT INTO favorite (user_id, media_kind, media_item_id, created_at_ms) VALUES
 ('u1', 'release', 'rel1', 10), ('u1', 'spoken_edition', 'ed1', 11), ('u3', 'recording', 'rec1', 12);
INSERT INTO playlist (id, user_id, name, created_at_ms, updated_at_ms) VALUES ('pl1', 'u1', 'Trip', 20, 21);
INSERT INTO playlist_item (id, playlist_id, ordinal, media_kind, media_item_id) VALUES
 ('i1', 'pl1', 0, 'release', 'rel1'), ('i2', 'pl1', 1, 'recording', 'rec2');
INSERT INTO playback_progress (user_id, media_kind, media_item_id, position_ms, duration_ms, state, playback_rate, hidden, updated_at_ms, finished_at_ms) VALUES
 ('u1', 'spoken_edition', 'ed1', %[2]d, %[1]d, 'in_progress', 1.5, 0, 30, NULL);
INSERT INTO bookmark (id, user_id, media_kind, media_item_id, position_ms, label, note, created_at_ms) VALUES
 ('b1', 'u1', 'spoken_edition', 'ed1', 5, 'Here', NULL, 40);
INSERT INTO play_history (user_id, media_kind, media_item_id, played_at_ms) VALUES ('u2', 'recording', 'rec1', 50);`,
		story.DurationMS, position))
	before, err := os.ReadFile(la)
	if err != nil {
		t.Fatal(err)
	}

	// import-local-audio, with the server stopped.
	database, err := db.OpenCurrentWritable(dbPath)
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now()
	work, err := NewLocalAudioWorkDir(dataDir, now)
	if err != nil {
		t.Fatal(err)
	}
	if again, err := NewLocalAudioWorkDir(dataDir, now); err != nil || again == work {
		t.Fatalf("two runs in the same second share %q (%v)", again, err)
	}
	opts := LocalAudioImport{From: la, Mounts: []Mount{{From: "/media", To: fixtures}}, WorkDir: work}
	var out strings.Builder
	plan, err := PlanLocalAudioImport(t.Context(), database, opts, &out)
	if err != nil {
		t.Fatal(err)
	}
	if err := WriteLocalAudioImport(t.Context(), database, plan, opts, &out); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{
		"Rain (admin, existing profile): 2 favorites, 1 playlists (" + fmt.Sprint(len(albums[one.AlbumID])+1) + " tracks), 1 progress, 0 recents; 1 bookmarks exported",
		"Mom (member, new profile): 0 favorites, 0 playlists (0 tracks), 0 progress, 1 recents; 0 bookmarks exported",
		"enzign-audio pair -profile 'Rain'\n", "enzign-audio pair -profile 'Mom'\n",
	} {
		if !strings.Contains(out.String(), want) {
			t.Errorf("output lacks %q:\n%s", want, out.String())
		}
	}
	if err := WriteLocalAudioImport(t.Context(), database, plan, opts, &out); !errors.Is(err, ErrLocalAudioImported) {
		t.Errorf("second run: err = %v, want ErrLocalAudioImported", err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"local-audio.zip", "bookmarks.json", "enzign-audio-before-import.db", "unmatched.csv"} {
		if _, err := os.Stat(filepath.Join(opts.WorkDir, name)); err != nil {
			t.Errorf("run folder lacks %s: %v", name, err)
		}
	}
	if after, _ := os.ReadFile(la); !bytes.Equal(before, after) {
		t.Errorf("the import changed Local Audio's database (sha %x -> %x)", sha256.Sum256(before), sha256.Sum256(after))
	}

	// Start the server again and pair each person.
	h = start()
	defer stop(h)
	rain, _ := h.pair("Rain")
	mom, _ := h.pair("Mom")
	var me apigen.Me
	if h.do(rain, http.MethodGet, "/me", "", http.StatusOK, &me); me.Profile.Role != apigen.Admin {
		t.Errorf("Rain's role = %v, want admin", me.Profile.Role)
	}
	if h.do(mom, http.MethodGet, "/me", "", http.StatusOK, &me); me.Profile.Role != apigen.Member {
		t.Errorf("Mom's role = %v, want member", me.Profile.Role)
	}

	var favorites apigen.FavoriteList
	h.do(rain, http.MethodGet, "/me/favorites", "", http.StatusOK, &favorites)
	var kinds []string
	for _, f := range favorites.Items {
		kinds = append(kinds, string(f.Kind))
	}
	if !reflect.DeepEqual(kinds, []string{"book", "album"}) {
		t.Errorf("Rain's favorites = %v, want book then album (newest first)", kinds)
	}

	var lists apigen.PlaylistList
	h.do(rain, http.MethodGet, "/me/playlists", "", http.StatusOK, &lists)
	if len(lists.Items) != 1 || lists.Items[0].Name != "Trip" {
		t.Fatalf("Rain's playlists = %+v", lists.Items)
	}
	var detail apigen.PlaylistDetail
	h.do(rain, http.MethodGet, "/me/playlists/"+lists.Items[0].Id, "", http.StatusOK, &detail)
	var tracks []string
	for _, it := range detail.Items {
		tracks = append(tracks, it.TrackId)
	}
	if want := append(append([]string{}, albums[one.AlbumID]...), two.ID); !reflect.DeepEqual(tracks, want) {
		t.Errorf("playlist tracks = %v, want the album in order then two: %v", tracks, want)
	}

	var progress apigen.ProgressList
	h.do(rain, http.MethodGet, "/me/progress", "", http.StatusOK, &progress)
	if len(progress.Items) != 1 {
		t.Fatalf("Rain's progress = %+v", progress.Items)
	}
	if p := progress.Items[0]; p.Kind != apigen.ProgressKindBook || p.Id != story.BookID || p.TrackId != story.ID ||
		p.PositionMs != position || p.PlaybackRate != 1.5 || p.DurationMs == nil || *p.DurationMs != story.DurationMS {
		t.Errorf("Rain's book position = %+v", p)
	}

	var recents apigen.RecentList
	h.do(mom, http.MethodGet, "/me/recents", "", http.StatusOK, &recents)
	if len(recents.Items) != 1 || recents.Items[0].Id != one.ID {
		t.Errorf("Mom's recents = %+v, want track one", recents.Items)
	}
	h.do(mom, http.MethodGet, "/me/favorites", "", http.StatusOK, &favorites)
	if len(favorites.Items) != 0 {
		t.Errorf("Mom sees favorites %+v", favorites.Items)
	}
}
