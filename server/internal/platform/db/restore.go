package db

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"

	"modernc.org/sqlite"
)

// Restore copies a pre-migration snapshot back into dbPath. Stop the server
// and any other SQLite clients before calling Restore.
func Restore(snapshot, dbPath string) (retErr error) {
	snapshot, err := filepath.Abs(snapshot)
	if err != nil {
		return fmt.Errorf("resolve snapshot path: %w", err)
	}
	dbPath, err = filepath.Abs(dbPath)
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

func restoreSnapshot(snapshot, dbPath string) error {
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

	// VACUUM INTO snapshots are standalone files. Open without creating or
	// modifying the snapshot or expecting sidecars.
	pool, err := sql.Open("sqlite", fileURI(snapshot, url.Values{"mode": {"ro"}, "immutable": {"1"}}))
	if err != nil {
		return err
	}
	defer func() { _ = pool.Close() }()
	ctx := context.Background()
	conn, err := pool.Conn(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = conn.Close() }()
	var check string
	if err := conn.QueryRowContext(ctx, "PRAGMA quick_check").Scan(&check); err != nil {
		return err
	}
	if check != "ok" {
		return fmt.Errorf("snapshot failed SQLite integrity check: %s", check)
	}

	// SQLite copies the snapshot in a destination transaction and handles any
	// existing WAL. Replacing the main file alone could replay stale WAL pages.
	destination := fileURI(dbPath, url.Values{"_pragma": {busyTimeout, "synchronous(FULL)"}})
	return conn.Raw(func(driverConn any) error {
		backuper, ok := driverConn.(interface {
			NewBackup(string) (*sqlite.Backup, error)
		})
		if !ok {
			return errors.New("SQLite driver does not support the backup API")
		}
		backup, err := backuper.NewBackup(destination)
		if err != nil {
			return err
		}
		_, err = backup.Step(-1)
		return errors.Join(err, backup.Finish())
	})
}
