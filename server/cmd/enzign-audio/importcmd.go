package main

import (
	"cmp"
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"path/filepath"
	"strings"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/app"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

const importUsage = "usage: enzign-audio import-local-audio -from LOCAL-AUDIO/app.db -dry-run [-map FROM=TO]... [-people NAME,NAME] [-data-dir DIR]"

type mounts []app.Mount

func (m *mounts) String() string { return fmt.Sprint(*m) }

func (m *mounts) Set(v string) error {
	from, to, ok := strings.Cut(v, "=")
	if !ok || !strings.HasPrefix(from, "/") || !filepath.IsAbs(to) {
		return errors.New("want FROM=TO with absolute paths, such as /media=/library")
	}
	*m = append(*m, app.Mount{From: from, To: to})
	return nil
}

// runImportLocalAudio plans moving Local Audio's people and their data into
// this server (ADR 0013). The server must be stopped: the command opens its
// database itself.
func runImportLocalAudio(args []string, getenv func(string) string, out io.Writer) error {
	fs := flag.NewFlagSet("import-local-audio", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	dataDir := fs.String("data-dir", cmp.Or(getenv("ENZIGN_AUDIO_DATA_DIR"), config.Defaults().DataDir), "this server's data directory")
	from := fs.String("from", "", "Local Audio's database file (app.db); it is copied, never changed")
	people := fs.String("people", "", "comma-separated Local Audio account names to carry over (default: all)")
	dryRun := fs.Bool("dry-run", false, "only report what would be carried over")
	var maps mounts
	fs.Var(&maps, "map", "a folder as Local Audio saw it and as this server sees it, FROM=TO (repeatable)")
	if err := fs.Parse(args); err != nil || fs.NArg() > 0 || *from == "" {
		return errors.New(importUsage)
	}
	if !*dryRun {
		return errors.New("this version only plans an import: run it with -dry-run")
	}
	database, err := db.OpenCurrent(filepath.Join(*dataDir, "enzign-audio.db"))
	if err != nil {
		return fmt.Errorf("open this server's database (stop the server first; it must have run once): %w", err)
	}
	defer func() { _ = database.Close() }()
	var names []string
	for n := range strings.SplitSeq(*people, ",") {
		if n = strings.TrimSpace(n); n != "" {
			names = append(names, n)
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Hour)
	defer cancel()
	work := app.LocalAudioWorkDir(*dataDir, time.Now())
	if _, err := app.PlanLocalAudioImport(ctx, database, app.LocalAudioImport{
		From: *from, Mounts: maps, People: names, WorkDir: work,
	}, out); err != nil {
		return err
	}
	_, err = fmt.Fprintf(out, "\nDry run: nothing was written. Report: %s\n", filepath.Join(work, "unmatched.csv"))
	return err
}
