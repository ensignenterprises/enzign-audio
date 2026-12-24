package main

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestBackupAndRestoreCommands(t *testing.T) {
	dir := t.TempDir()
	database, err := db.Open(filepath.Join(dir, "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	getenv := func(name string) string {
		if name == "ENZIGN_AUDIO_DATA_DIR" {
			return dir
		}
		return ""
	}
	now := time.Date(2026, 12, 24, 5, 6, 7, 0, time.UTC)
	var out bytes.Buffer
	if err := runBackup(nil, getenv, now, &out); err != nil {
		t.Fatal(err)
	}
	backup := filepath.Join(dir, "backups", "enzign-audio-backup-20261224-050607.db")
	if _, err := os.Stat(backup); err != nil || !strings.Contains(out.String(), backup) {
		t.Fatalf("backup: %v, output %q", err, out.String())
	}
	if err := runRestore([]string{backup}, getenv, &out); err == nil || !strings.Contains(err.Error(), "must be stopped") {
		t.Fatalf("restore under a running server: %v", err)
	}
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	if err := runRestore([]string{"-data-dir", dir, backup}, getenv, &out); err != nil {
		t.Fatal(err)
	}
	for _, args := range [][]string{nil, {"one", "two"}} {
		if err := runRestore(args, getenv, &out); err == nil || err.Error() != restoreUsage {
			t.Errorf("restore %v: %v", args, err)
		}
	}
}
