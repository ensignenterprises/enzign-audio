package localaudio

import (
	"archive/zip"
	"encoding/json"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func archiveSnapshot(t *testing.T, h household) string {
	t.Helper()
	work := t.TempDir()
	src, err := OpenSource(t.Context(), h.db, work)
	if err != nil {
		t.Fatal(err)
	}
	if err := src.Close(); err != nil {
		t.Fatal(err)
	}
	return work
}

func readExport(t *testing.T, work string) map[string]string {
	t.Helper()
	path := filepath.Join(work, "local-audio.zip")
	info, err := os.Stat(path)
	if err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("export permissions: %v, %v", info, err)
	}
	reader, err := zip.OpenReader(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = reader.Close() }()
	entries := map[string]string{}
	for _, f := range reader.File {
		r, err := f.Open()
		if err != nil {
			t.Fatal(err)
		}
		data, err := io.ReadAll(r)
		_ = r.Close()
		if err != nil {
			t.Fatal(err)
		}
		entries[f.Name] = string(data)
	}
	return entries
}

func TestArchiveSelectedPeopleAndSharedBooks(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	h.exec(t, `
INSERT INTO book VALUES ('b','Story','A','epub','hash','ready',NULL,'rev','u2',1,1);
INSERT INTO book_revision VALUES ('rev','b',1,x'00ff01','hash',10,1);
INSERT INTO book_progress VALUES ('u1','b','rev',2,3,'excluded',1,1,1),('u2','b','rev',5,7,NULL,1,1,0);
INSERT INTO book_annotation VALUES ('a','u1','rev',1,'note',1,2,3,4,'quote','saved note',1);
INSERT INTO book_pronunciation VALUES ('id','Ada','ada','pronunciation',0,1,1);
INSERT INTO learn_attempt VALUES ('u1','attempt','{}',2),('u2','excluded','{}',3);
INSERT INTO learn_settings VALUES ('u1','{}'),('u3','guest');
INSERT INTO voice VALUES ('v','Test','custom','engine','key','r','en',NULL,'consent','words','/ignored','`+sum([]byte("wav"))+`','/ignored',0,1),
 ('other','Excluded','custom','engine','other','r','en','u2','','','/ignored',NULL,NULL,0,1);
INSERT INTO narration VALUES ('n','b','rev','tts','v',NULL,'Test','ready',1,1),
 ('excluded','b','rev','tts','other',NULL,'Other','ready',1,1),
 ('recorded','b','rev','recording',NULL,'ed1','Recording','ready',1,1);
INSERT INTO narration_track VALUES ('n',1,1,NULL,'/ignored',20,x'01','ok','ready','hash'),
 ('n',2,2,NULL,'/ignored',0,NULL,NULL,'failed',''),
 ('excluded',1,1,NULL,'/ignored',20,NULL,NULL,'ready',''),
 ('recorded',1,NULL,'asset','/ignored',20,NULL,NULL,'ready','');`)
	root := filepath.Dir(h.db)
	audio := map[string]string{"voices/v/reference.wav": "wav", "voices/v/sample.m4a": "sample", "books/b/narrations/n/1.m4a": "chapter"}
	for name, content := range audio {
		path := filepath.Join(root, name)
		if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	work := archiveSnapshot(t, h)
	people := []Person{{Account: Account{ID: "u1", Name: "Listener"}}}
	if err := ExportArchive(t.Context(), work, root, people); err != nil {
		t.Fatal(err)
	}
	got := readExport(t, work)
	for k, v := range audio {
		if got[k] != v {
			t.Fatalf("missing audio %s", k)
		}
	}
	for name, fragment := range map[string]string{
		"manifest.json": `"voicesEnabled":false`, "book_progress.jsonl": `"silent":1`,
		"book_annotation.jsonl": "saved note", "voice.jsonl": "consent", "book_pronunciation.jsonl": "pronunciation",
		"learn_attempt.jsonl": "attempt", "learn_settings.jsonl": "u1", "narration_track.jsonl": `"sync":"AQ=="`,
	} {
		if !strings.Contains(got[name], fragment) {
			t.Errorf("%s lacks %q", name, fragment)
		}
	}
	var rev struct{ Content []byte }
	if err := json.Unmarshal([]byte(got["book_revision.jsonl"]), &rev); err != nil || string(rev.Content) != "\x00\xff\x01" {
		t.Fatalf("revision did not round trip: %v", err)
	}
	if !strings.Contains(got["narration_track.jsonl"], "asset") {
		t.Fatal("missing recording asset link")
	}
	for name, text := range got {
		if strings.Contains(text, "excluded") || strings.Contains(text, "u2") || strings.Contains(text, "guest") || strings.Contains(text, "/ignored") || strings.Contains(text, "password_hash") {
			t.Fatalf("unexpected private data in %s", name)
		}
	}
	if err := ExportArchive(t.Context(), work, root, people); !errors.Is(err, os.ErrExist) {
		t.Fatalf("overwrote archive: %v", err)
	}
}

func TestArchiveRefusesMissingOrRedirectedVoice(t *testing.T) {
	h := newHousehold(t, SchemaVersion)
	h.exec(t, `INSERT INTO voice VALUES ('v','Test','custom','e','k','r','en',NULL,'','','/untrusted','invalid',NULL,0,1)`)
	root := filepath.Dir(h.db)
	work := archiveSnapshot(t, h)
	reject := func() {
		t.Helper()
		if err := ExportArchive(t.Context(), work, root, nil); err == nil {
			t.Fatal("published incomplete export")
		}
		if _, err := os.Stat(filepath.Join(work, "local-audio.zip")); !errors.Is(err, os.ErrNotExist) {
			t.Fatal("partial archive left behind")
		}
	}
	reject()
	dir := filepath.Join(root, "voices", "v")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "reference.wav")
	if err := os.WriteFile(path, []byte("wrong hash"), 0o600); err != nil {
		t.Fatal(err)
	}
	reject()
	if err := os.Rename(path, path+".old"); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink("reference.wav.old", path); err != nil {
		t.Skip("symlinks unavailable")
	}
	base, err := os.OpenRoot(root)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = base.Close() }()
	writer := zip.NewWriter(io.Discard)
	if err := archiveAudio(t.Context(), base, writer, "voices/v/reference.wav", ""); err == nil {
		t.Fatal("accepted a symlink")
	}
	_ = writer.Close()
	reject()
	if err := collectAudio("voice", map[string]any{"id": "../outside"}, map[string]string{}); err == nil {
		t.Fatal("unsafe voice ID")
	}
}

func TestArchiveBeforeAnnotations(t *testing.T) {
	h := newHousehold(t, 19)
	h.exec(t, `DROP TABLE book_annotation; ALTER TABLE book_progress DROP COLUMN silent;`)
	work := archiveSnapshot(t, h)
	if err := ExportArchive(t.Context(), work, filepath.Dir(h.db), nil); err != nil {
		t.Fatal(err)
	}
	got := readExport(t, work)
	if _, ok := got["book_annotation.jsonl"]; ok || !strings.Contains(got["manifest.json"], `"schema":19`) {
		t.Fatal("archive did not follow the source version")
	}
}
