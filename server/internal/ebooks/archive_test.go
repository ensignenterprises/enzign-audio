package ebooks

import (
	"archive/zip"
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func syntheticExport(t *testing.T, raw string, corrupt bool) string {
	t.Helper()
	var blob bytes.Buffer
	z := gzip.NewWriter(&blob)
	if _, err := io.WriteString(z, raw+"\n"); err != nil {
		t.Fatal(err)
	}
	if err := z.Close(); err != nil {
		t.Fatal(err)
	}
	hash := fmt.Sprintf("%x", sha256.Sum256([]byte(raw)))
	if corrupt {
		hash = "invalid"
	}
	row, err := json.Marshal(map[string]any{"id": "r2", "book_id": "one", "content": blob.Bytes(), "sha256": hash})
	if err != nil {
		t.Fatal(err)
	}
	var data bytes.Buffer
	out := zip.NewWriter(&data)
	for name, contents := range map[string]string{
		"manifest.json": `{"format":"enzign-local-audio/1"}`,
		"book.jsonl": `{"id":"one","title":"../Test","current_revision_id":"r2","status":"ready"}
{"id":"two","status":"importing"}`,
		"book_revision.jsonl":   "{\"id\":\"r1\",\"book_id\":\"one\"}\n" + string(row) + "\n",
		"voices/private.wav":    "do not import",
		"book_annotation.jsonl": "do not import",
	} {
		w, err := out.Create(name)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := io.WriteString(w, contents); err != nil {
			t.Fatal(err)
		}
	}
	if err := out.Close(); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(t.TempDir(), "local-audio.zip")
	if err := os.WriteFile(path, data.Bytes(), 0600); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestArchiveRestoresOnlyCurrentText(t *testing.T) {
	const raw = `{"format":1,"chapters":[{"title":"Dawn","words":["Hello","there.","More."],"blocks":[{"start":0,"end":2},{"start":2,"end":3}]}]}`
	dir := t.TempDir()
	path := syntheticExport(t, raw, false)
	if added, skipped, err := ImportArchive(t.Context(), path, dir); err != nil || added != 1 || skipped != 1 {
		t.Fatalf("import = %d, %d, %v", added, skipped, err)
	}
	if added, skipped, err := ImportArchive(t.Context(), path, dir); err != nil || added != 0 || skipped != 2 {
		t.Fatalf("retry = %d, %d, %v", added, skipped, err)
	}
	entries, err := os.ReadDir(dir)
	if err != nil || len(entries) != 1 || !strings.HasSuffix(entries[0].Name(), ".txt") {
		t.Fatal("expected one book")
	}
	data, err := os.ReadFile(filepath.Join(dir, entries[0].Name()))
	if err != nil || string(data) != "Chapter 1: Dawn\n\nHello there.\n\nMore.\n\n" {
		t.Fatalf("text = %q, %v", data, err)
	}
	for _, bad := range []string{syntheticExport(t, raw, true), syntheticExport(t, strings.Replace(raw, `"end":3`, `"end":5`, 1), false)} {
		if _, _, err := ImportArchive(t.Context(), bad, dir); !errors.Is(err, invalidArchive) {
			t.Fatalf("invalid revision = %v", err)
		}
	}
}
