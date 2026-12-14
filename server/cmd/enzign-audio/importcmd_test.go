package main

import (
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/app"
)

func TestImportLocalAudioFlags(t *testing.T) {
	dataDir := t.TempDir()
	env := func(string) string { return "" }
	for _, args := range [][]string{
		{"-dry-run"},
		{"-from", "app.db", "-dry-run", "-replace"},
		{"-from", "app.db", "extra"},
		{"-from", "app.db", "-map", "media=/library"},
	} {
		err := runImportLocalAudio(append(args, "-data-dir", dataDir), env, io.Discard)
		if err == nil || !strings.Contains(err.Error(), "usage:") {
			t.Errorf("%q: err = %v, want usage", args, err)
		}
	}
	// A server that never ran has no database to import into, and none is created.
	err := runImportLocalAudio([]string{"-from", "app.db", "-data-dir", dataDir}, env, io.Discard)
	if err == nil || !strings.Contains(err.Error(), "stop the server first") {
		t.Errorf("no database: err = %v", err)
	}
	if matches, _ := filepath.Glob(filepath.Join(dataDir, "*")); len(matches) != 0 {
		t.Errorf("the import created %v", matches)
	}
}

func TestImportLocalAudioRefusesItsOwnDatabase(t *testing.T) {
	dataDir := t.TempDir()
	server := filepath.Join(dataDir, "enzign-audio.db")
	if err := os.WriteFile(server, []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(t.TempDir(), "app.db")
	if err := os.Link(server, link); err != nil {
		t.Skip("hard links unavailable:", err)
	}
	for _, mode := range []string{"-dry-run", "-replace"} {
		err := runImportLocalAudio([]string{"-from", link, "-data-dir", dataDir, mode}, func(string) string { return "" }, io.Discard)
		if !errors.Is(err, app.ErrLocalAudioIsServer) {
			t.Errorf("%s: err = %v, want ErrLocalAudioIsServer", mode, err)
		}
	}
	if data, _ := os.ReadFile(server); string(data) != "x" {
		t.Error("the database changed")
	}
}
