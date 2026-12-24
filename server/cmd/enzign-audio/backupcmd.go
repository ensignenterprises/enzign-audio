package main

import (
	"cmp"
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

const (
	backupUsage  = "usage: enzign-audio backup [-data-dir DIR] [FILE]"
	restoreUsage = "usage: enzign-audio restore [-data-dir DIR] FILE"
)

func dataDirFlag(fs *flag.FlagSet, getenv func(string) string) *string {
	fs.SetOutput(io.Discard)
	return fs.String("data-dir", cmp.Or(getenv("ENZIGN_AUDIO_DATA_DIR"), config.Defaults().DataDir), "the server's data directory")
}

// runBackup copies the database to a file while the server runs. It covers
// profiles, pairings, playlists, favorites, progress and the library index,
// not the audio files.
func runBackup(args []string, getenv func(string) string, now time.Time, out io.Writer) error {
	fs := flag.NewFlagSet("backup", flag.ContinueOnError)
	dataDir := dataDirFlag(fs, getenv)
	if err := fs.Parse(args); err != nil || fs.NArg() > 1 {
		return errors.New(backupUsage)
	}
	dest := fs.Arg(0)
	if dest == "" {
		dir := filepath.Join(*dataDir, "backups")
		if err := os.MkdirAll(dir, 0o700); err != nil {
			return err
		}
		dest = filepath.Join(dir, "enzign-audio-backup-"+now.UTC().Format("20060102-150405")+".db")
	}
	// Ctrl-C or stopping the container cleans up instead of leaving half a copy.
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ctx, cancel := context.WithTimeout(ctx, time.Hour)
	defer cancel()
	if err := db.Backup(ctx, filepath.Join(*dataDir, "enzign-audio.db"), dest); err != nil {
		return err
	}
	_, err := fmt.Fprintf(out, "Backed up to %s\nKeep it private: it holds the server's identity. Copy it to another device.\n", dest)
	return err
}

// runRestore replaces the database of a stopped server with a backup.
func runRestore(args []string, getenv func(string) string, out io.Writer) error {
	fs := flag.NewFlagSet("restore", flag.ContinueOnError)
	dataDir := dataDirFlag(fs, getenv)
	if err := fs.Parse(args); err != nil || fs.NArg() != 1 {
		return errors.New(restoreUsage)
	}
	if err := db.RestoreBackup(fs.Arg(0), filepath.Join(*dataDir, "enzign-audio.db")); err != nil {
		return fmt.Errorf("restore (the server must be stopped): %w", err)
	}
	_, err := fmt.Fprintf(out, "Restored %s\nThe previous database is kept in %s with .before-restore- in its name. Start the server now.\n", fs.Arg(0), *dataDir)
	return err
}
