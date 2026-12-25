package uploads

import (
	"context"
	"errors"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func put(t *testing.T, root, name, content string) {
	t.Helper()
	p := filepath.Join(root, filepath.FromSlash(name))
	if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(p, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
}

// files lists the audio in a library folder.
func files(t *testing.T, root string) []string {
	t.Helper()
	var found []string
	err := fs.WalkDir(os.DirFS(root), ".", func(p string, d fs.DirEntry, err error) error {
		if err == nil && !d.IsDir() {
			found = append(found, p)
		}
		return err
	})
	if err != nil {
		t.Fatal(err)
	}
	return found
}

// chunked sends content a few bytes at a time and completes it.
func (f *fixture) chunked(t *testing.T, ctx context.Context, req Request, content string) Upload {
	t.Helper()
	req.Size = int64(len(content))
	u, err := f.svc.Create(ctx, req)
	if err != nil {
		t.Fatal(err)
	}
	for u.Offset < u.Size {
		end := min(u.Offset+4, u.Size)
		if u, err = f.svc.Append(ctx, u.ID, u.Offset, strings.NewReader(content[u.Offset:end])); err != nil {
			t.Fatal(err)
		}
	}
	if u, err = f.svc.Complete(ctx, u.ID); err != nil {
		t.Fatal(err)
	}
	return u
}

func TestASongTheLibraryHasIsNotStoredTwice(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	put(t, f.music, "Artist/Album/One.mp3", "AUDIO the same song")
	put(t, f.music, "Artist/Album/Two.mp3", "AUDIO the same sonG") // Differs in the last byte.
	f.lib.listed = map[string][]string{"m": {"Artist/Album/Two.mp3", "Gone.mp3", "Artist/Album/One.mp3"}}

	u := f.chunked(t, ctx, Request{RootID: "m", FileName: "Copy.mp3", Folder: "Uploads"}, "AUDIO the same song")
	if !u.Existing || !u.Completed || !u.Indexed || u.Path != "Artist/Album/One.mp3" || u.ScanID != "" {
		t.Fatalf("same song = %+v", u)
	}
	if again, err := f.svc.Complete(ctx, u.ID); err != nil || again.Path != u.Path || !again.Existing {
		t.Fatalf("repeated complete = %+v, %v", again, err)
	}
	if got := files(t, f.music); len(got) != 2 || len(f.lib.indexed) != 0 {
		t.Fatalf("files %v, indexed %v", got, f.lib.indexed)
	}

	other := f.chunked(t, ctx, Request{RootID: "m", FileName: "Copy.mp3", Folder: "Uploads"}, "AUDIO another songs")
	if other.Existing || other.Path != "Uploads/Copy.mp3" {
		t.Fatalf("a different song of the same size = %+v", other)
	}
	// Its first bytes were the same, and are not lost.
	if got := readFile(t, filepath.Join(f.music, "Uploads", "Copy.mp3")); got != "AUDIO another songs" {
		t.Fatalf("stored %q", got)
	}
}

// An import can stop after a file is stored and before it is indexed.
func TestAnUnlistedCopyInTheSameFolderIsFoundAndIndexed(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	put(t, f.story, "Book/01.mp3", "AUDIO other")
	put(t, f.story, "Book/01 (2).mp3", "AUDIO part1")
	u := f.chunked(t, ctx, Request{RootID: "s", FileName: "01.mp3", Folder: "Book"}, "AUDIO part1")
	if !u.Existing || u.Path != "Book/01 (2).mp3" || u.ScanID != "scan-1" {
		t.Fatalf("resumed part = %+v", u)
	}
	if len(f.lib.indexed) != 1 || f.lib.indexed[0][0] != "Book/01 (2).mp3" {
		t.Fatalf("indexed %v", f.lib.indexed)
	}
}

// Books are folders, so a part two books share belongs in both.
func TestBooksKeepTheirOwnCopyOfASharedPart(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	put(t, f.story, "First/00 Jingle.mp3", "AUDIO jingle")
	put(t, f.story, "Whole.m4b", "AUDIO a whole book")
	f.lib.listed = map[string][]string{"s": {"First/00 Jingle.mp3", "Whole.m4b"}}
	part := f.chunked(t, ctx, Request{RootID: "s", FileName: "00 Jingle.mp3", Folder: "Second"}, "AUDIO jingle")
	if part.Existing || part.Path != "Second/00 Jingle.mp3" {
		t.Fatalf("shared part = %+v", part)
	}
	// An M4B file is a book by itself, wherever it is.
	whole := f.chunked(t, ctx, Request{RootID: "s", FileName: "Whole.m4b", Folder: "Uploads"}, "AUDIO a whole book")
	if !whole.Existing || whole.Path != "Whole.m4b" {
		t.Fatalf("whole book = %+v", whole)
	}
}

// The library's copy stands in for the upload's bytes until it changes. Then
// the app has to send them again.
func TestStartsOverWhenTheLibrarysCopyChanges(t *testing.T) {
	changes := map[string]func(file string) error{
		"changed": func(file string) error {
			return errors.Join(os.WriteFile(file, []byte("AUDIO NEW"), 0o600), os.Chtimes(file, time.Unix(1, 0), time.Unix(1, 0)))
		},
		"deleted": os.Remove,
	}
	for name, change := range changes {
		for _, sent := range []string{"AUDIO", "AUDIO old"} {
			t.Run(name+" after "+sent, func(t *testing.T) {
				f := newFixture(t, false)
				ctx := as(t, admin)
				put(t, f.music, "Song.mp3", "AUDIO old")
				f.lib.listed = map[string][]string{"m": {"Song.mp3"}}
				u, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "Song.mp3", Folder: "Uploads", Size: 9})
				if err != nil {
					t.Fatal(err)
				}
				if _, err := f.svc.Append(ctx, u.ID, 0, strings.NewReader(sent)); err != nil {
					t.Fatal(err)
				}
				if err := change(filepath.Join(f.music, "Song.mp3")); err != nil {
					t.Fatal(err)
				}
				if len(sent) == 9 {
					_, err = f.svc.Complete(ctx, u.ID)
				} else {
					_, err = f.svc.Append(ctx, u.ID, int64(len(sent)), strings.NewReader(" old"))
				}
				if !errors.Is(err, errTwinChanged) {
					t.Fatalf("after the change = %v", err)
				}
				if got, err := f.svc.Get(ctx, u.ID); err != nil || got.Offset != 0 {
					t.Fatalf("get = %+v, %v", got, err)
				}
				if _, err := f.svc.Append(ctx, u.ID, 0, strings.NewReader("AUDIO old")); err != nil {
					t.Fatal(err)
				}
				done, err := f.svc.Complete(ctx, u.ID)
				if err != nil || done.Existing || done.Path != "Uploads/Song.mp3" {
					t.Fatalf("complete = %+v, %v", done, err)
				}
				if got := readFile(t, filepath.Join(f.music, "Uploads", "Song.mp3")); got != "AUDIO old" {
					t.Fatalf("stored %q", got)
				}
			})
		}
	}
}

// A broken connection and an overlong chunk are handled as for any upload.
func TestResumesWhileTheLibrarysCopyMatches(t *testing.T) {
	f := newFixture(t, false)
	ctx := as(t, admin)
	put(t, f.music, "Song.mp3", "AUDIO same")
	f.lib.listed = map[string][]string{"m": {"Song.mp3"}}
	u, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "Song.mp3", Size: 10})
	if err != nil {
		t.Fatal(err)
	}
	broken := io.MultiReader(strings.NewReader("AUDIO"), iotestErr{})
	if got, err := f.svc.Append(ctx, u.ID, 0, broken); !errors.Is(err, errChunk) || got.Offset != 5 {
		t.Fatalf("broken append = %+v, %v", got, err)
	}
	if got, err := f.svc.Append(ctx, u.ID, 5, strings.NewReader(" same and more")); !errors.Is(err, errTooMuch) || got.Offset != 5 {
		t.Fatalf("overlong append = %+v, %v", got, err)
	}
	if _, err := f.svc.Append(ctx, u.ID, 5, strings.NewReader(" same")); err != nil {
		t.Fatal(err)
	}
	if done, err := f.svc.Complete(ctx, u.ID); err != nil || !done.Existing || done.Path != "Song.mp3" {
		t.Fatalf("complete = %+v, %v", done, err)
	}
}
