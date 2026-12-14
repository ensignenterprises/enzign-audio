package main

import (
	"io"
	"path/filepath"
	"strings"
	"testing"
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
