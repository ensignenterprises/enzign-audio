package db

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"time"
)

const (
	snapshotPrefix = "enzign-audio-pre-"
	snapshotTime   = "20060102T150405.000000000Z"
	keepSnapshots  = 3
)

var snapshotName = regexp.MustCompile(`^` + snapshotPrefix + `\d{8}T\d{6}\.\d{9}Z-v\d+-to-v\d+\.db$`)

// snapshotBeforeMigration writes a consistent copy of the database next to
// it, named as a pending install, and returns its path. Keeping it on the
// database's filesystem lets a failed migration roll back with one rename.
// It also makes sure the backups directory exists, so a successful upgrade
// can keep the copy there.
func snapshotBeforeMigration(ctx context.Context, pool *sql.DB, dbPath string, from, to int64) (string, error) {
	if err := os.MkdirAll(backupDir(dbPath), 0o700); err != nil {
		return "", err
	}
	dir := filepath.Dir(dbPath)
	tmp, err := os.CreateTemp(dir, ".snapshot-*")
	if err != nil {
		return "", err
	}
	defer func() { _ = os.Remove(tmp.Name()) }()

	_, vacuumErr := pool.ExecContext(ctx, "VACUUM INTO ?", tmp.Name())
	var syncErr error
	if vacuumErr == nil {
		syncErr = tmp.Sync()
	}
	if err := errors.Join(vacuumErr, syncErr, tmp.Close()); err != nil {
		return "", err
	}
	stamp := time.Now().UTC().Format(snapshotTime)
	name := fmt.Sprintf("%s%s-v%d-to-v%d.db", snapshotPrefix, stamp, from, to)
	staged := filepath.Join(dir, installPrefix(dbPath)+name)
	if err := os.Rename(tmp.Name(), staged); err != nil {
		return "", err
	}
	return staged, syncDirectory(dir)
}

// archiveSnapshot moves a migration's snapshot from next to the database
// into the backups directory and prunes old snapshots. The upgrade has
// already committed, so this is best-effort housekeeping.
func archiveSnapshot(staged, dbPath string) error {
	dir := backupDir(dbPath)
	name := strings.TrimPrefix(filepath.Base(staged), installPrefix(dbPath))
	dest := filepath.Join(dir, name)
	if err := os.Rename(staged, dest); err != nil {
		// The backups directory may be on another filesystem.
		tmp, err := copyToTemp(staged, dir, ".snapshot-*")
		if err != nil {
			return err
		}
		if err := os.Rename(tmp, dest); err != nil {
			_ = os.Remove(tmp)
			return err
		}
		_ = os.Remove(staged)
	}
	if err := errors.Join(syncDirectory(dir), syncDirectory(filepath.Dir(dbPath))); err != nil {
		return err
	}
	return pruneSnapshots(dir, name)
}

func syncDirectory(path string) error {
	if runtime.GOOS == "windows" {
		// Windows does not support syncing directory handles with File.Sync.
		return nil
	}
	dir, err := os.Open(path) //nolint:gosec // configured data directory or its backups subdirectory
	if err != nil {
		return err
	}
	defer func() { _ = dir.Close() }()
	return dir.Sync()
}

func pruneSnapshots(dir, newest string) error {
	entries, err := os.ReadDir(dir) // sorted by name, which starts with the timestamp
	if err != nil {
		return err
	}
	// Reserve a slot for the snapshot we just wrote, even if the clock moved back.
	kept := 1
	for i := len(entries) - 1; i >= 0; i-- {
		entry := entries[i]
		name := entry.Name()
		if name == newest || !entry.Type().IsRegular() || !snapshotName.MatchString(name) {
			continue
		}
		if kept < keepSnapshots {
			kept++
			continue
		}
		if err := os.Remove(filepath.Join(dir, name)); err != nil {
			return fmt.Errorf("prune old snapshot: %w", err)
		}
	}
	return nil
}
