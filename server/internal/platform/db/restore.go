package db

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"time"
)

// sidecars are the files SQLite keeps next to a database. A restore moves
// them aside with the database, so stale WAL pages can't be replayed.
var sidecars = []string{"", "-wal", "-shm", "-journal"}

// Restore copies a pre-migration snapshot back into dbPath. Stop the server
// and any other SQLite clients before calling Restore. The replaced database
// and its sidecars are kept next to it with a ".before-restore-" suffix.
func Restore(snapshot, dbPath string) (retErr error) {
	snapshot, err := filepath.Abs(snapshot)
	if err != nil {
		return fmt.Errorf("resolve snapshot path: %w", err)
	}
	dbPath, err = canonicalPath(dbPath)
	if err != nil {
		return fmt.Errorf("resolve restore target: %w", err)
	}
	lock, err := lockDatabase(dbPath)
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, lock.Close()) }()
	if err := restoreSnapshot(snapshot, dbPath, true); err != nil {
		return fmt.Errorf("restore SQLite snapshot: %w", err)
	}
	return nil
}

// restoreSnapshot replaces the database at dbPath with a verified copy of
// snapshot. The caller must hold the database lock with no open connections.
// It replaces files rather than writing through SQLite, so a destination
// with a damaged header can still be restored.
func restoreSnapshot(snapshot, dbPath string, keepReplaced bool) error {
	info, err := os.Stat(snapshot)
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() || info.Size() == 0 {
		return errors.New("snapshot must be a nonempty SQLite file")
	}
	dest, err := os.Stat(dbPath)
	if err == nil && os.SameFile(info, dest) {
		return errors.New("snapshot and restore target are the same file")
	}
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	if err := verifySnapshot(snapshot); err != nil {
		return err
	}

	dir := filepath.Dir(dbPath)
	staged, err := stageCopy(snapshot, dir)
	if err != nil {
		return err
	}
	defer func() { _ = os.Remove(staged) }()

	suffix := ".before-restore-" + time.Now().UTC().Format(snapshotTime)
	var replaced []string
	for _, sidecar := range sidecars {
		from := dbPath + sidecar
		if _, err := os.Lstat(from); errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err := os.Rename(from, from+suffix); err != nil {
			return fmt.Errorf("move aside the current database: %w", err)
		}
		replaced = append(replaced, from+suffix)
	}
	if err := os.Rename(staged, dbPath); err != nil {
		return err
	}
	if err := syncDirectory(dir); err != nil {
		return err
	}
	if !keepReplaced {
		for _, path := range replaced {
			_ = os.Remove(path)
		}
	}
	return nil
}

// verifySnapshot opens the snapshot read-only and runs SQLite's quick check.
func verifySnapshot(snapshot string) error {
	pool, err := sql.Open("sqlite", fileURI(snapshot, url.Values{"mode": {"ro"}, "immutable": {"1"}}))
	if err != nil {
		return err
	}
	defer func() { _ = pool.Close() }()
	var check string
	if err := pool.QueryRowContext(context.Background(), "PRAGMA quick_check").Scan(&check); err != nil {
		return err
	}
	if check != "ok" {
		return fmt.Errorf("snapshot failed SQLite integrity check: %s", check)
	}
	return nil
}

// stageCopy copies snapshot into a private, synced temporary file in dir.
func stageCopy(snapshot, dir string) (_ string, retErr error) {
	src, err := os.Open(snapshot) //nolint:gosec // operator-chosen snapshot file
	if err != nil {
		return "", err
	}
	defer func() { _ = src.Close() }()
	dst, err := os.CreateTemp(dir, ".restore-*")
	if err != nil {
		return "", err
	}
	defer func() {
		if retErr != nil {
			_ = os.Remove(dst.Name())
		}
	}()
	_, copyErr := io.Copy(dst, src)
	var syncErr error
	if copyErr == nil {
		syncErr = dst.Sync()
	}
	if err := errors.Join(copyErr, syncErr, dst.Close()); err != nil {
		return "", err
	}
	return dst.Name(), nil
}
