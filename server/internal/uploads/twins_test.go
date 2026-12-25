package uploads

import (
	"context"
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

func TestAFileChangedDuringTheUploadIsNotTakenForACopy(t *testing.T) {
	for name, change := range map[string]func(t *testing.T, file string){
		"changed": func(t *testing.T, file string) {
			t.Helper()
			if err := os.WriteFile(file, []byte("AUDIO NEW"), 0o600); err != nil {
				t.Fatal(err)
			}
			if err := os.Chtimes(file, time.Unix(1, 0), time.Unix(1, 0)); err != nil {
				t.Fatal(err)
			}
		},
		"deleted": func(t *testing.T, file string) {
			t.Helper()
			if err := os.Remove(file); err != nil {
				t.Fatal(err)
			}
		},
	} {
		t.Run(name, func(t *testing.T) {
			f := newFixture(t, false)
			ctx := as(t, admin)
			put(t, f.music, "Song.mp3", "AUDIO old")
			f.lib.listed = map[string][]string{"m": {"Song.mp3"}}
			u, err := f.svc.Create(ctx, Request{RootID: "m", FileName: "Song.mp3", Folder: "Uploads", Size: 9})
			if err != nil {
				t.Fatal(err)
			}
			if _, err := f.svc.Append(ctx, u.ID, 0, strings.NewReader("AUDIO old")); err != nil {
				t.Fatal(err)
			}
			change(t, filepath.Join(f.music, "Song.mp3"))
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
