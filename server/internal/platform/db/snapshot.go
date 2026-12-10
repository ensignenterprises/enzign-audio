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
	"time"
)

const (
	snapshotPrefix = "enzign-audio-pre-"
	snapshotTime   = "20060102T150405.000000000Z"
	keepSnapshots  = 3
)

// snapshotBeforeMigration writes a consistent copy of the database into dir
// and returns its path. It doesn't prune: old snapshots are pruned only after
// the migration succeeds, so failed retries can't evict the rollback point.
func snapshotBeforeMigration(ctx context.Context, pool *sql.DB, dir string, from, to int64) (string, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return "", err
	}
	staged, err := os.CreateTemp(dir, ".snapshot-*")
	if err != nil {
		return "", err
	}
	defer func() { _ = os.Remove(staged.Name()) }()

	// Publish a snapshot only after SQLite finishes writing the standalone copy.
	_, vacuumErr := pool.ExecContext(ctx, "VACUUM INTO ?", staged.Name())
	var syncErr error
	if vacuumErr == nil {
		syncErr = staged.Sync()
	}
	if err := errors.Join(vacuumErr, syncErr, staged.Close()); err != nil {
		return "", err
	}
	stamp := time.Now().UTC().Format(snapshotTime)
	name := fmt.Sprintf("%s%s-v%d-to-v%d.db", snapshotPrefix, stamp, from, to)
	snapshot := filepath.Join(dir, name)
	if err := os.Rename(staged.Name(), snapshot); err != nil {
		return "", err
	}
	if err := syncDirectory(dir); err != nil {
		return "", err
	}
	if err := syncDirectory(filepath.Dir(dir)); err != nil {
		return "", err
	}
	return snapshot, nil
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
	pattern := regexp.MustCompile(`^` + snapshotPrefix + `\d{8}T\d{6}\.\d{9}Z-v\d+-to-v\d+\.db$`)
	// Reserve a slot for the snapshot we just wrote, even if the clock moved back.
	kept := 1
	for i := len(entries) - 1; i >= 0; i-- {
		entry := entries[i]
		name := entry.Name()
		if name == newest || !entry.Type().IsRegular() || !pattern.MatchString(name) {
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
