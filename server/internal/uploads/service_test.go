package uploads

import (
	"context"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

type fakeLibrary struct {
	roots   []Root
	indexed [][]string
}

func (f *fakeLibrary) UploadRoots() []Root       { return f.roots }
func (f *fakeLibrary) AudioExtensions() []string { return []string{".mp3", ".m4b"} }
func (f *fakeLibrary) IndexFiles(_ string, paths []string) (string, error) {
	f.indexed = append(f.indexed, paths)
	return "scan-1", nil
}

// fakeProber accepts files that start with "AUDIO".
type fakeProber struct{}

func (fakeProber) ProbeFile(_ context.Context, f *os.File) (probe.Result, error) {
	if !hasPrefix(f, []byte("AUDIO")) {
		return probe.Result{}, probe.ErrInvalidMedia
	}
	return probe.Result{}, nil
}

type fixture struct {
	svc   *Service
	lib   *fakeLibrary
	music string
	story string
	now   time.Time
}

func newFixture(t *testing.T, members bool) *fixture {
	t.Helper()
	f := &fixture{music: t.TempDir(), story: t.TempDir(), now: time.Unix(1_700_000_000, 0)}
	f.lib = &fakeLibrary{roots: []Root{{"m", f.music, config.Music}, {"s", f.story, config.Spoken}}}
	f.svc = New(f.lib, fakeProber{}, Options{MemberUploads: members, MaxFileBytes: 1 << 20, Now: func() time.Time { return f.now }})
	return f
}

var (
	admin  = caller.Caller{Kind: caller.Device, ProfileID: "owner", Admin: true}
	member = caller.Caller{Kind: caller.Device, ProfileID: "member"}
)

func as(t *testing.T, c caller.Caller) context.Context { return caller.With(t.Context(), c) }

// upload sends content in one chunk and completes it.
func (f *fixture) upload(t *testing.T, ctx context.Context, req Request, content string) (Upload, error) {
	t.Helper()
	req.Size = int64(len(content))
	u, err := f.svc.Create(ctx, req)
	if err != nil {
		return u, err
	}
	if _, err := f.svc.Append(ctx, u.ID, 0, strings.NewReader(content)); err != nil {
		t.Fatalf("append: %v", err)
	}
	return f.svc.Complete(ctx, u.ID)
}

func readFile(t *testing.T, path string) string {
	t.Helper()
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return string(data)
}

func TestUploadInChunksAndResume(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	content := "AUDIO and the rest of the song"
	u, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "Song.mp3", Folder: "Uploads/Artist", Size: int64(len(content))})
	if err != nil || u.Path != "Uploads/Artist/Song.mp3" {
		t.Fatalf("create = %+v, %v", u, err)
	}
	if _, err := f.svc.Complete(ctx, u.ID); !errors.Is(err, errIncomplete) {
		t.Fatalf("complete before bytes = %v", err)
	}
	// The connection breaks after 7 bytes; those are kept.
	broken := io.MultiReader(strings.NewReader(content[:7]), iotestErr{})
	if got, err := f.svc.Append(ctx, u.ID, 0, broken); !errors.Is(err, errChunk) || got.Offset != 7 {
		t.Fatalf("broken append = %+v, %v", got, err)
	}
	if _, err := f.svc.Append(ctx, u.ID, 0, strings.NewReader(content)); !errors.Is(err, errOffset) {
		t.Fatalf("stale offset = %v", err)
	}
	if got, err := f.svc.Get(ctx, u.ID); err != nil || got.Offset != 7 {
		t.Fatalf("get = %+v, %v", got, err)
	}
	if _, err := f.svc.Append(ctx, u.ID, 7, strings.NewReader(content[7:]+"extra")); !errors.Is(err, errTooMuch) {
		t.Fatalf("overlong chunk = %v", err)
	}
	if got, err := f.svc.Append(ctx, u.ID, 7, strings.NewReader(content[7:])); err != nil || got.Offset != got.Size {
		t.Fatalf("resume = %+v, %v", got, err)
	}
	done, err := f.svc.Complete(ctx, u.ID)
	if err != nil || !done.Completed || !done.Indexed || done.ScanID != "scan-1" || done.Path != "Uploads/Artist/Song.mp3" {
		t.Fatalf("complete = %+v, %v", done, err)
	}
	if got := readFile(t, filepath.Join(f.music, "Uploads", "Artist", "Song.mp3")); got != content {
		t.Fatalf("stored %q", got)
	}
	if again, err := f.svc.Complete(ctx, u.ID); err != nil || again.Path != done.Path {
		t.Fatalf("repeated complete = %+v, %v", again, err)
	}
	if len(f.lib.indexed) != 1 || f.lib.indexed[0][0] != "Uploads/Artist/Song.mp3" {
		t.Fatalf("indexed %v", f.lib.indexed)
	}
	if parts, _ := os.ReadDir(filepath.Join(f.music, stagingDir)); len(parts) != 0 {
		t.Fatalf("staging left %v", parts)
	}
}

type iotestErr struct{}

func (iotestErr) Read([]byte) (int, error) { return 0, io.ErrUnexpectedEOF }

func TestUploadNeverOverwrites(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	if err := os.WriteFile(filepath.Join(f.music, "Song.mp3"), []byte("original"), 0o600); err != nil {
		t.Fatal(err)
	}
	u, err := f.upload(t, ctx, Request{RootID: "m", FileName: "Song.mp3"}, "AUDIO new")
	if err != nil || u.Path != "Song (2).mp3" {
		t.Fatalf("upload = %+v, %v", u, err)
	}
	if readFile(t, filepath.Join(f.music, "Song.mp3")) != "original" {
		t.Fatal("existing file was replaced")
	}
}

func TestWhoMayUpload(t *testing.T) {
	f := newFixture(t, false)
	req := Request{RootID: "m", FileName: "a.mp3", Size: 5}
	for _, c := range []caller.Caller{member, {Kind: caller.Anonymous}, {Kind: caller.Pairing}} {
		if _, err := f.svc.Create(as(t, c), req); !errors.Is(err, errForbidden) {
			t.Errorf("%+v create = %v", c, err)
		}
	}
	if p, err := f.svc.Policy(as(t, member)); err != nil || p.Allowed || len(p.Folders) != 0 {
		t.Fatalf("member policy = %+v, %v", p, err)
	}
	if _, err := f.svc.Policy(t.Context()); !errors.Is(err, errForbidden) {
		t.Fatalf("anonymous policy = %v", err)
	}
	if _, err := f.svc.Create(as(t, caller.Caller{Kind: caller.LocalAdmin}), req); err != nil {
		t.Fatalf("admin socket = %v", err)
	}
	canceled, cancel := context.WithCancel(as(t, admin))
	cancel()
	if _, err := f.svc.Create(canceled, req); !errors.Is(err, errForbidden) {
		t.Fatalf("revoked device = %v", err)
	}

	open := newFixture(t, true)
	p, err := open.svc.Policy(as(t, member))
	if err != nil || !p.Allowed || len(p.Folders) != 2 {
		t.Fatalf("member policy with uploads on = %+v, %v", p, err)
	}
	u, err := open.svc.Create(as(t, member), req)
	if err != nil {
		t.Fatal(err)
	}
	// Another profile cannot see or touch it.
	for _, op := range []func(context.Context) error{
		func(ctx context.Context) error { _, err := open.svc.Get(ctx, u.ID); return err },
		func(ctx context.Context) error { return open.svc.Cancel(ctx, u.ID) },
		func(ctx context.Context) error { _, err := open.svc.Complete(ctx, u.ID); return err },
	} {
		if err := op(as(t, admin)); !errors.Is(err, errNotFound) {
			t.Errorf("other profile = %v", err)
		}
	}
}

func TestUploadRejectsUnsafeNamesAndTypes(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	for _, req := range []Request{
		{RootID: "m", FileName: "../escape.mp3"},
		{RootID: "m", FileName: "a/b.mp3"},
		{RootID: "m", FileName: `a\b.mp3`},
		{RootID: "m", FileName: ".hidden.mp3"},
		{RootID: "m", FileName: "CON.mp3"},
		{RootID: "m", FileName: "bad\x00.mp3"},
		{RootID: "m", FileName: "a.mp3", Folder: ".."},
		{RootID: "m", FileName: "a.mp3", Folder: "a/../b"},
		{RootID: "m", FileName: "a.mp3", Folder: "/abs"},
		{RootID: "m", FileName: "a.mp3", Folder: "a//b"},
		{RootID: "m", FileName: "a.mp3", Folder: stagingDir},
	} {
		req.Size = 5
		if _, err := f.svc.Create(ctx, req); !errors.Is(err, errInvalidName) {
			t.Errorf("%+v = %v", req, err)
		}
	}
	for _, req := range []Request{
		{RootID: "m", FileName: "tool.exe"},
		{RootID: "m", FileName: "book.epub"}, // books go to spoken folders
	} {
		req.Size = 5
		if _, err := f.svc.Create(ctx, req); !errors.Is(err, errExtension) {
			t.Errorf("%+v = %v", req, err)
		}
	}
	for _, size := range []int64{0, 2 << 20} {
		if _, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "a.mp3", Size: size}); !errors.Is(err, errSize) {
			t.Errorf("size %d = %v", size, err)
		}
	}
	if _, err := f.svc.Create(ctx, Request{RootID: "missing", FileName: "a.mp3", Size: 5}); !errors.Is(err, errRootNotFound) {
		t.Errorf("missing root = %v", err)
	}
}

func TestUploadCannotFollowLinksOutOfTheFolder(t *testing.T) {
	f := newFixture(t, false)
	outside := t.TempDir()
	if err := os.Symlink(outside, filepath.Join(f.music, "link")); err != nil {
		t.Skipf("cannot create test symlink: %v", err)
	}
	if _, err := f.upload(t, as(t, admin), Request{RootID: "m", FileName: "a.mp3", Folder: "link"}, "AUDIO x"); err == nil {
		t.Fatal("upload through a link succeeded")
	}
	if entries, _ := os.ReadDir(outside); len(entries) != 0 {
		t.Fatalf("wrote outside the folder: %v", entries)
	}
}

func TestUploadChecksContent(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	epub := "PK\x03\x04" + strings.Repeat("\x00", 26) + "mimetypeapplication/epub+zip" + "rest"
	for name, tc := range map[string]struct {
		root, file, content string
		ok                  bool
	}{
		"audio":       {"m", "a.mp3", "AUDIO", true},
		"not audio":   {"m", "b.mp3", "<html>", false},
		"pdf":         {"s", "c.pdf", "%PDF-1.7 ...", true},
		"fake pdf":    {"s", "d.pdf", "PK\x03\x04", false},
		"epub":        {"s", "e.epub", epub, true},
		"plain zip":   {"s", "f.epub", "PK\x03\x04" + strings.Repeat("x", 60), false},
		"text":        {"s", "g.txt", "Chapter one\r\n\tIt was a dark night.\f", true},
		"binary text": {"s", "h.txt", "abc\x00def", false},
		"bad utf8":    {"s", "i.txt", "abc\xffdef", false},
	} {
		u, err := f.upload(t, ctx, Request{RootID: tc.root, FileName: tc.file}, tc.content)
		dir := map[string]string{"m": f.music, "s": f.story}[tc.root]
		_, statErr := os.Stat(filepath.Join(dir, tc.file))
		if tc.ok != (err == nil) || tc.ok != (statErr == nil) {
			t.Errorf("%s: upload = %+v, %v; stored: %v", name, u, err, statErr)
		}
		if !tc.ok && !errors.Is(err, errInvalidContent) {
			t.Errorf("%s: error = %v", name, err)
		}
		if tc.ok && strings.HasSuffix(tc.file, ".mp3") != u.Indexed {
			t.Errorf("%s: indexed = %v", name, u.Indexed)
		}
	}
	if parts, _ := os.ReadDir(filepath.Join(f.music, stagingDir)); len(parts) != 0 {
		t.Fatalf("rejected uploads left %v", parts)
	}
}

func TestUploadsExpireAndStalePartsAreSwept(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	stale := filepath.Join(f.music, stagingDir, "OLD.part")
	if err := os.MkdirAll(filepath.Dir(stale), 0o750); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(stale, []byte("left by a restart"), 0o600); err != nil {
		t.Fatal(err)
	}
	u, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "a.mp3", Size: 5})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(stale); !os.IsNotExist(err) {
		t.Fatalf("stale part kept: %v", err)
	}
	f.now = f.now.Add(Expiry + time.Minute)
	if _, err := f.svc.Get(ctx, u.ID); !errors.Is(err, errNotFound) {
		t.Fatalf("expired upload = %v", err)
	}
	if _, err := os.Stat(filepath.Join(f.music, partPath(u.ID))); !os.IsNotExist(err) {
		t.Fatalf("expired part kept: %v", err)
	}
}

func TestCancelAndLimitOpenUploads(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	var first Upload
	for i := range maxOpen {
		u, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "a.mp3", Size: 5})
		if err != nil {
			t.Fatal(err)
		}
		if i == 0 {
			first = u
		}
	}
	if _, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "a.mp3", Size: 5}); !errors.Is(err, errTooMany) {
		t.Fatalf("over the limit = %v", err)
	}
	if err := f.svc.Cancel(ctx, first.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(f.music, partPath(first.ID))); !os.IsNotExist(err) {
		t.Fatalf("canceled part kept: %v", err)
	}
	if _, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "a.mp3", Size: 5}); err != nil {
		t.Fatalf("after cancel = %v", err)
	}
}

func TestRevokedDeviceStopsMidChunk(t *testing.T) {
	f := newFixture(t, false)
	ctx, cancel := context.WithCancel(as(t, admin))
	u, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "a.mp3", Size: 10})
	if err != nil {
		t.Fatal(err)
	}
	// The device is revoked after the first read of the body.
	body := io.MultiReader(strings.NewReader("AUDIO"), readFunc(func([]byte) (int, error) {
		cancel()
		return 0, nil
	}), strings.NewReader("tail!"))
	if got, err := f.svc.Append(ctx, u.ID, 0, body); !errors.Is(err, errChunk) || got.Offset != 5 {
		t.Fatalf("append = %+v, %v", got, err)
	}
}

type readFunc func([]byte) (int, error)

func (f readFunc) Read(p []byte) (int, error) { return f(p) }

func TestUnfinishedUploadsShareOneReservation(t *testing.T) {
	f := newFixture(t, false)
	f.svc.opts.MaxFileBytes = maxReserved
	if _, err := f.svc.Create(as(t, admin), Request{RootID: "m", FileName: "a.mp3", Size: maxReserved}); err != nil {
		t.Fatal(err)
	}
	if _, err := f.svc.Create(as(t, member), Request{RootID: "m", FileName: "b.mp3", Size: 1}); !errors.Is(err, errForbidden) {
		t.Fatalf("member = %v", err)
	}
	if _, err := f.svc.Create(as(t, caller.Caller{Kind: caller.LocalAdmin}), Request{RootID: "m", FileName: "b.mp3", Size: 1}); !errors.Is(err, errServerFull) {
		t.Fatalf("over the reservation = %v", err)
	}
}
