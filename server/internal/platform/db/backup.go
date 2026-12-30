package db

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// ErrNotBackup reports a file RestoreBackup won't install: not this server's
// database, or one from a newer server.
var ErrNotBackup = errors.New("db: not a backup this server can use")

// Backup writes a verified copy of the database at path to dest, which must
// not exist. The server may be running: SQLite copies one consistent state
// while others write. The copy holds the server's identity and the devices'
// credential digests, so only its owner can read it. It gets its final name
// only once it is complete, so an interrupted backup never looks finished.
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
	if _, err := os.Lstat(dest); !errors.Is(err, os.ErrNotExist) {
		return fmt.Errorf("%s already exists", dest)
	}
	work, err := os.MkdirTemp(filepath.Dir(dest), ".backup-*")
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, os.RemoveAll(work)) }()
	pool, err := sql.Open("sqlite", fileURI(path, url.Values{"mode": {"ro"}, "_pragma": {busyTimeout}}))
	if err != nil {
		return fmt.Errorf("open SQLite: %w", err)
	}
	defer func() { retErr = errors.Join(retErr, pool.Close()) }()
	unfinished := filepath.Join(work, "backup.db")
	if err := (&DB{DB: pool}).Snapshot(ctx, unfinished); err != nil {
		return fmt.Errorf("copy the database: %w", err)
	}
	if err := verifySnapshot(unfinished); err != nil {
		return fmt.Errorf("check the copy: %w", err)
	}
	if err := publish(unfinished, dest); err != nil {
		return err
	}
	return syncDirectory(filepath.Dir(dest))
}

const (
	backupPrefix = "enzign-audio-backup-"
	backupTime   = "20060102-150405"
)

// BackupFile names a backup made now in the data directory's backups folder,
// which it creates if needed.
func BackupFile(dataDir string, now time.Time) (string, error) {
	dir := filepath.Join(dataDir, "backups")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return "", err
	}
	return filepath.Join(dir, backupPrefix+now.UTC().Format(backupTime)+".db"), nil
}

// LatestBackup finds the newest backup that BackupFile named. The path is
// empty if there is none.
func LatestBackup(dataDir string) (path string, made time.Time, err error) {
	dir := filepath.Join(dataDir, "backups")
	files, err := os.ReadDir(dir)
	if errors.Is(err, os.ErrNotExist) {
		return "", time.Time{}, nil
	}
	for _, file := range files {
		if at, err := time.Parse(backupPrefix+backupTime+".db", file.Name()); err == nil && at.After(made) {
			path, made = filepath.Join(dir, file.Name()), at
		}
	}
	return path, made, err
}

// publish gives a finished file its name without replacing another one.
func publish(from, to string) error {
	err := os.Link(from, to)
	if err == nil || errors.Is(err, os.ErrExist) {
		return err
	}
	// Some shares have no hard links. A backup started in the same second
	// could then be replaced, which loses nothing.
	return os.Rename(from, to)
}

// RestoreBackup is Restore for a file an operator chose. It works on a copy,
// adds the write-ahead log beside the file, if any, and makes sure the result
// is this server's database and not from a newer version. The next start
// upgrades an older one.
func RestoreBackup(backup, dbPath string) (retErr error) {
	info, err := os.Stat(backup)
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() || info.Size() == 0 {
		return fmt.Errorf("%w: %s is not a database file", ErrNotBackup, backup)
	}
	work, err := os.MkdirTemp(filepath.Dir(dbPath), ".restore-*")
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, os.RemoveAll(work)) }()
	whole := filepath.Join(work, "whole.db")
	if err := copyWithLog(backup, whole); err != nil {
		return err
	}
	if err := checkBackup(whole, filepath.Join(work, "upgraded.db")); err != nil {
		return err
	}
	return Restore(whole, dbPath)
}

// logBeside names the write-ahead log that belongs to a database file. A
// server that stopped uncleanly leaves recent changes there, and a restore
// keeps the replaced database and its log with the same suffix.
func logBeside(file string) string {
	if base, suffix, ok := strings.Cut(file, ".before-restore-"); ok {
		return base + "-wal.before-restore-" + suffix
	}
	return file + "-wal"
}

// copyWithLog copies a database and its write-ahead log into the one file to.
func copyWithLog(from, to string) error {
	if err := copyFile(from, to); err != nil {
		return err
	}
	switch err := copyFile(logBeside(from), to+"-wal"); {
	case errors.Is(err, os.ErrNotExist):
		return nil
	case err != nil:
		return err
	}
	pool, err := writablePool(to)
	if err != nil {
		return err
	}
	pool.SetMaxOpenConns(1)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	var busy, frames, moved int
	err = pool.QueryRowContext(ctx, "PRAGMA wal_checkpoint(TRUNCATE)").Scan(&busy, &frames, &moved)
	if err := errors.Join(err, pool.Close()); err != nil {
		return fmt.Errorf("%w: read the changes in its -wal file: %w", ErrNotBackup, err)
	}
	if busy != 0 {
		return errors.New("db: could not add the backup's -wal file")
	}
	return nil
}

func copyFile(from, to string) error {
	tmp, err := copyToTemp(from, filepath.Dir(to), ".copy-*")
	if err != nil {
		return err
	}
	return os.Rename(tmp, to)
}

// checkBackup upgrades a copy of the backup the way the next start will, and
// compares the result with the tables this server makes.
func checkBackup(backup, upgraded string) (retErr error) {
	if err := verifySnapshot(backup); err != nil {
		return fmt.Errorf("%w: %w", ErrNotBackup, err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	pool, err := sql.Open("sqlite", fileURI(backup, url.Values{"mode": {"ro"}, "immutable": {"1"}}))
	if err != nil {
		return err
	}
	var version int64
	err = pool.QueryRowContext(ctx, `SELECT coalesce(max(version_id), 0) FROM `+versionTable+` WHERE is_applied = 1`).Scan(&version)
	if err := errors.Join(err, pool.Close()); err != nil {
		return fmt.Errorf("%w: %w", ErrNotBackup, err)
	}
	latest, err := latestVersion()
	if err != nil {
		return err
	}
	if version > latest {
		return fmt.Errorf("%w: it is from a newer server (database version %d, this server has %d)", ErrNotBackup, version, latest)
	}
	if err := copyFile(backup, upgraded); err != nil {
		return err
	}
	database, err := Open(upgraded)
	if err != nil {
		return fmt.Errorf("%w: it can't be upgraded: %w", ErrNotBackup, err)
	}
	defer func() { retErr = errors.Join(retErr, database.Close()) }()
	if err := checkLayout(ctx, database.DB); err != nil {
		return fmt.Errorf("%w: %w", ErrNotBackup, err)
	}
	return nil
}
