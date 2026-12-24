package db

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/url"
	"os"
	"time"
)

// ErrNotBackup reports a file RestoreBackup won't install: not this server's
// database, or one from a newer server.
var ErrNotBackup = errors.New("db: not a backup this server can use")

// Backup writes a verified copy of the database at path to dest, which must
// not exist. The server may be running: SQLite copies one consistent state
// while others write. The copy holds the server's identity and the devices'
// credential digests, so only its owner can read it.
func Backup(ctx context.Context, path, dest string) (retErr error) {
	path, err := canonicalPath(path)
	if err != nil {
		return fmt.Errorf("resolve database path: %w", err)
	}
	if _, err := os.Stat(path); err != nil {
		return fmt.Errorf("%w: %w", ErrNotCurrent, err)
	}
	if _, err := os.Lstat(installMarker(path)); !errors.Is(err, os.ErrNotExist) {
		return fmt.Errorf("%w: a database replacement is pending", ErrNotCurrent)
	}
	pool, err := sql.Open("sqlite", fileURI(path, url.Values{"mode": {"ro"}, "_pragma": {busyTimeout}}))
	if err != nil {
		return fmt.Errorf("open SQLite: %w", err)
	}
	defer func() { retErr = errors.Join(retErr, pool.Close()) }()
	if err := (&DB{DB: pool}).Snapshot(ctx, dest); err != nil {
		return fmt.Errorf("copy the database: %w", err)
	}
	if err := verifySnapshot(dest); err != nil {
		return errors.Join(fmt.Errorf("check the copy: %w", err), os.Remove(dest))
	}
	return nil
}

// RestoreBackup is Restore for a file an operator chose: it first makes sure
// the file is this server's database and not from a newer version. The next
// start upgrades an older one.
func RestoreBackup(backup, dbPath string) error {
	if err := checkBackup(backup); err != nil {
		return err
	}
	return Restore(backup, dbPath)
}

func checkBackup(backup string) (retErr error) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	if info, err := os.Stat(backup); err != nil {
		return err
	} else if !info.Mode().IsRegular() {
		return fmt.Errorf("%w: %s is not a file", ErrNotBackup, backup)
	}
	pool, err := sql.Open("sqlite", fileURI(backup, url.Values{"mode": {"ro"}, "immutable": {"1"}}))
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, pool.Close()) }()
	var version int64
	if err := pool.QueryRowContext(ctx, `SELECT max(version_id) FROM `+versionTable+` WHERE is_applied = 1`).Scan(&version); err != nil {
		return fmt.Errorf("%w: %w", ErrNotBackup, err)
	}
	latest, err := latestVersion()
	if err != nil {
		return err
	}
	if version > latest {
		return fmt.Errorf("%w: it is from a newer server (database version %d, this server has %d)", ErrNotBackup, version, latest)
	}
	return nil
}
