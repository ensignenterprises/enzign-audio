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

const importUsage = "usage: enzign-audio import-local-audio -from LOCAL-AUDIO/app.db [-dry-run | -replace] [-map FROM=TO]... [-people NAME,NAME] [-data-dir DIR]"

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

// runImportLocalAudio moves Local Audio's people and their data into this
// server (ADR 0013), or with -dry-run only reports what it would do. The
// server must be stopped: the command opens its database itself.
func runImportLocalAudio(args []string, getenv func(string) string, out io.Writer) (retErr error) {
	fs := flag.NewFlagSet("import-local-audio", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	dataDir := fs.String("data-dir", cmp.Or(getenv("ENZIGN_AUDIO_DATA_DIR"), config.Defaults().DataDir), "this server's data directory")
	from := fs.String("from", "", "Local Audio's database file (app.db); it is copied, never changed")
	people := fs.String("people", "", "comma-separated Local Audio account names to carry over (default: all)")
	dryRun := fs.Bool("dry-run", false, "only report what would be carried over")
	replace := fs.Bool("replace", false, "redo an earlier import; only safe before anyone uses this server")
	var maps mounts
	fs.Var(&maps, "map", "a folder as Local Audio saw it and as this server sees it, FROM=TO (repeatable)")
	if err := fs.Parse(args); err != nil || fs.NArg() > 0 || *from == "" || (*dryRun && *replace) {
		return errors.New(importUsage)
	}
	dbPath := filepath.Join(*dataDir, "enzign-audio.db")
	if err := app.CheckLocalAudioSource(*from, dbPath); err != nil {
		return err
	}
	open := db.OpenCurrentWritable
	if *dryRun {
		open = db.OpenCurrent
	}
	database, err := open(dbPath)
	if err != nil {
		return fmt.Errorf("open this server's database (stop the server first; it must have run once): %w", err)
	}
	defer func() { retErr = errors.Join(retErr, database.Close()) }()
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Hour)
	defer cancel()
	imported, err := app.LocalAudioImported(ctx, database)
	if err != nil {
		return err
	}
	if imported && !*replace && !*dryRun {
		return app.ErrLocalAudioImported
	}
	var names []string
	for n := range strings.SplitSeq(*people, ",") {
		if n = strings.TrimSpace(n); n != "" {
			names = append(names, n)
		}
	}
	work, err := app.NewLocalAudioWorkDir(*dataDir, time.Now())
	if err != nil {
		return fmt.Errorf("create the run folder: %w", err)
	}
	opts := app.LocalAudioImport{From: *from, Mounts: maps, People: names, WorkDir: work, Replace: *replace}
	plan, err := app.PlanLocalAudioImport(ctx, database, opts, out)
	if err != nil {
		return err
	}
	if *dryRun {
		note := ""
		if imported {
			note = " This server already holds an import; a real run needs -replace."
		}
		_, err = fmt.Fprintf(out, "\nDry run: nothing was written.%s Report: %s\n", note, filepath.Join(work, "unmatched.csv"))
		return err
	}
	if err := app.WriteLocalAudioImport(ctx, database, plan, opts, out); err != nil {
		return err
	}
	_, err = fmt.Fprintf(out, "Report: %s\n", filepath.Join(work, "unmatched.csv"))
	return err
}

func runImportEbooks(args []string, getenv func(string) string, out io.Writer) error {
	fs := flag.NewFlagSet("import-ebooks", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	from := fs.String("from", "", "Local Audio archive")
	dir := fs.String("ebook-dir", getenv("ENZIGN_AUDIO_EBOOK_DIR"), "folder shared with all paired profiles")
	if err := fs.Parse(args); err != nil || fs.NArg() != 0 || *from == "" || !filepath.IsAbs(*dir) {
		return errors.New("usage: enzign-audio import-ebooks -from PATH/local-audio.zip -ebook-dir ABSOLUTE_SHARED_FOLDER")
	}
	added, skipped, err := app.ImportEbooks(context.Background(), *from, *dir)
	_, writeErr := fmt.Fprintf(out, "Shared %d books. Skipped %d existing or unfinished books. Voices and personal data remain in the archive.\n", added, skipped)
	return errors.Join(err, writeErr)
}
