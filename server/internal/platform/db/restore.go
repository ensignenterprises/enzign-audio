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

// sidecars are the files SQLite keeps next to a database, the database
// itself first. They are replaced together so stale WAL pages can't be
// replayed into a different database.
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
	if err := restoreSnapshot(snapshot, dbPath); err != nil {
		return fmt.Errorf("restore SQLite snapshot: %w", err)
	}
	return nil
}

// restoreSnapshot installs a verified copy of snapshot at dbPath, keeping
// the replaced files. The caller holds the database lock with no open
// connections. It swaps files rather than writing through SQLite, so a
// database with a damaged header can still be restored. The current files
// are kept by hard link (or copy) without moving them, and the swap is a
// pending install, so an interruption at any point either leaves the
// current database untouched or is finished by the next start. A restore
// also replaces any install left pending by an interrupted migration: the
// operator's choice wins.
func restoreSnapshot(snapshot, dbPath string) error {
	if err := checkRestore(snapshot, dbPath); err != nil {
		return err
	}
	dir := filepath.Dir(dbPath)
	stamp := time.Now().UTC().Format(snapshotTime)
	tmp, err := copyToTemp(snapshot, dir, ".restore-*")
	if err != nil {
		return err
	}
	staged := filepath.Join(dir, installPrefix(dbPath)+"restore-"+stamp)
	if err := os.Rename(tmp, staged); err != nil {
		_ = os.Remove(tmp)
		return err
	}

	suffix := ".before-restore-" + stamp
	for _, sidecar := range sidecars {
		from := dbPath + sidecar
		if _, err := os.Lstat(from); errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err := keepCopy(from, from+suffix); err != nil {
			_ = os.Remove(staged)
			return fmt.Errorf("keep the current database: %w", err)
		}
	}
	if err := markInstall(dbPath, staged); err != nil {
		_ = os.Remove(staged)
		return err
	}
	return finishInstall(dbPath)
}

// checkRestore rejects a snapshot that isn't a sound SQLite file, and a
// target that exists but isn't a regular file.
func checkRestore(snapshot, dbPath string) error {
	info, err := os.Stat(snapshot) //nolint:gosec // operator-chosen snapshot or our own
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() || info.Size() == 0 {
		return errors.New("snapshot must be a nonempty SQLite file")
	}
	dest, err := os.Lstat(dbPath)
	switch {
	case errors.Is(err, os.ErrNotExist):
	case err != nil:
		return err
	case !dest.Mode().IsRegular():
		return errors.New("restore target must be a database file")
	case os.SameFile(info, dest):
		return errors.New("snapshot and restore target are the same file")
	}
	return verifySnapshot(snapshot)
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

// keepCopy preserves src at dst without moving src: a hard link when the
// filesystem supports one, otherwise a copy.
func keepCopy(src, dst string) error {
	if err := os.Link(src, dst); err == nil {
		return nil
	}
	tmp, err := copyToTemp(src, filepath.Dir(dst), ".keep-*")
	if err != nil {
		return err
	}
	if err := os.Rename(tmp, dst); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

// copyToTemp copies src into a private, synced temporary file in dir.
func copyToTemp(src, dir, pattern string) (_ string, retErr error) {
	in, err := os.Open(src) //nolint:gosec // operator-chosen snapshot or the database itself
	if err != nil {
		return "", err
	}
	defer func() { _ = in.Close() }()
	out, err := os.CreateTemp(dir, pattern)
	if err != nil {
		return "", err
	}
	defer func() {
		if retErr != nil {
			_ = os.Remove(out.Name())
		}
	}()
	_, copyErr := io.Copy(out, in)
	var syncErr error
	if copyErr == nil {
		syncErr = out.Sync()
	}
	if err := errors.Join(copyErr, syncErr, out.Close()); err != nil {
		return "", err
	}
	return out.Name(), nil
}
