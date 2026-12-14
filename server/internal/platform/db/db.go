// Package db opens and migrates the server's SQLite database.
package db

import (
	"context"
	"database/sql"
	"embed"
	"errors"
	"fmt"
	"io/fs"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"time"

	"github.com/gofrs/flock"
	_ "modernc.org/sqlite" // registers the "sqlite" driver
)

//go:embed migrations/*.sql
var migrations embed.FS

const busyTimeout = "busy_timeout(10000)"

// DB is a SQLite pool with exclusive ownership of the server database file.
type DB struct {
	*sql.DB
	lock *flock.Flock
}

// Open opens a SQLite database, creating it and applying pending migrations.
func Open(path string) (*DB, error) {
	source, err := fs.Sub(migrations, "migrations")
	if err != nil {
		return nil, err
	}
	return open(path, source)
}

// ErrNotCurrent reports a database OpenCurrent won't open: missing, in the
// middle of a replacement, or on an older schema.
var ErrNotCurrent = errors.New("db: database is not current; start the server once to create or upgrade it")

// OpenCurrent opens the existing server database like Open, but never
// creates, upgrades or finishes replacing it. Use it for tools that must not
// change the database, such as a dry run.
func OpenCurrent(path string) (*DB, error) {
	source, err := fs.Sub(migrations, "migrations")
	if err != nil {
		return nil, err
	}
	if path, err = filepath.Abs(path); err != nil {
		return nil, fmt.Errorf("resolve database path: %w", err)
	}
	if _, err := os.Stat(path); err != nil {
		return nil, fmt.Errorf("%w: %w", ErrNotCurrent, err)
	}
	if _, err := os.Lstat(installMarker(path)); err == nil {
		return nil, fmt.Errorf("%w: a database replacement is pending", ErrNotCurrent)
	}
	return openWith(path, source, true)
}

func open(path string, source fs.FS) (*DB, error) { return openWith(path, source, false) }

func openWith(path string, source fs.FS, currentOnly bool) (_ *DB, retErr error) {
	path, err := filepath.Abs(path)
	if err != nil {
		return nil, fmt.Errorf("resolve database path: %w", err)
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return nil, fmt.Errorf("create database directory: %w", err)
	}
	// Lock the real file, so a symlinked path can't take a second lock.
	if path, err = canonicalPath(path); err != nil {
		return nil, fmt.Errorf("resolve database path: %w", err)
	}
	lock, err := lockDatabase(path)
	if err != nil {
		return nil, err
	}
	defer func() {
		if retErr != nil {
			retErr = errors.Join(retErr, lock.Close())
		}
	}()

	if err := finishInstall(path); err != nil {
		return nil, fmt.Errorf("finish an interrupted database replacement: %w", err)
	}
	if err := protectFiles(path); err != nil {
		return nil, fmt.Errorf("restrict database permissions: %w", err)
	}

	pool, err := sql.Open("sqlite", fileURI(path, url.Values{
		"_pragma": {busyTimeout, "journal_mode(WAL)", "foreign_keys(ON)", "synchronous(FULL)"},
		"_txlock": {"immediate"},
	}))
	if err != nil {
		return nil, fmt.Errorf("open SQLite: %w", err)
	}
	defer func() {
		if retErr != nil {
			retErr = errors.Join(retErr, pool.Close())
		}
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	var journalMode string
	if err := pool.QueryRowContext(ctx, "PRAGMA journal_mode").Scan(&journalMode); err != nil {
		return nil, fmt.Errorf("open SQLite in WAL mode: %w", err)
	}
	if journalMode != "wal" {
		return nil, fmt.Errorf("open SQLite in WAL mode: SQLite reported %q", journalMode)
	}
	if rollBack, err := migrate(ctx, pool, path, source, currentOnly); err != nil {
		if !rollBack {
			return nil, err
		}
		// Put the database back the way it was, so the previous version can
		// start. If the pool didn't close cleanly or the swap fails, the
		// recorded install is finished on the next start instead.
		if closeErr := pool.Close(); closeErr != nil {
			return nil, errors.Join(err, closeErr)
		}
		if rbErr := finishInstall(path); rbErr != nil {
			return nil, errors.Join(err, fmt.Errorf("roll back failed migration (retried on next start): %w", rbErr))
		}
		return nil, err
	}
	return &DB{DB: pool, lock: lock}, nil
}

// Close closes the database pool and releases ownership of the database file.
func (d *DB) Close() error {
	return errors.Join(d.DB.Close(), d.lock.Close())
}

// Check verifies that SQLite can read the server's metadata table.
func (d *DB) Check(ctx context.Context) error {
	var hasMetadata bool
	return d.QueryRowContext(ctx, "SELECT EXISTS (SELECT 1 FROM server_meta)").Scan(&hasMetadata)
}

func lockDatabase(path string) (*flock.Flock, error) {
	lock := flock.New(path + ".lock")
	locked, err := lock.TryLock()
	if err != nil {
		return nil, fmt.Errorf("lock SQLite database: %w", err)
	}
	if !locked {
		return nil, errors.New("SQLite database is already open by another server or restore")
	}
	return lock, nil
}

// canonicalPath resolves symlinks in path. If the file doesn't exist yet, it
// resolves its directory instead. A dangling symlink is rejected.
func canonicalPath(path string) (string, error) {
	path, err := filepath.Abs(path)
	if err != nil {
		return "", err
	}
	resolved, err := filepath.EvalSymlinks(path)
	if err == nil {
		return resolved, nil
	}
	if !errors.Is(err, fs.ErrNotExist) {
		return "", err
	}
	if info, lerr := os.Lstat(path); lerr == nil && info.Mode()&fs.ModeSymlink != 0 {
		return "", errors.New("database path is a symlink to a missing file")
	}
	dir, err := filepath.EvalSymlinks(filepath.Dir(path))
	if errors.Is(err, fs.ErrNotExist) {
		return path, nil
	}
	if err != nil {
		return "", err
	}
	return filepath.Join(dir, filepath.Base(path)), nil
}

// protectFiles makes the database and its sidecars readable only by the
// server's user, even inside a shared data directory. SQLite gives new
// sidecars the database file's permissions.
func protectFiles(path string) error {
	f, err := os.OpenFile(path, os.O_RDWR|os.O_CREATE, 0o600) //nolint:gosec // configured data directory
	if err != nil {
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	if runtime.GOOS == "windows" {
		return nil // Windows ignores Unix permission bits; ACLs come from the directory.
	}
	for _, sidecar := range sidecars {
		info, err := os.Lstat(path + sidecar)
		if errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err != nil {
			return err
		}
		if info.Mode().IsRegular() && info.Mode().Perm()&0o077 != 0 {
			if err := os.Chmod(path+sidecar, 0o600); err != nil {
				return err
			}
		}
	}
	return nil
}

func fileURI(path string, options url.Values) string {
	path = filepath.ToSlash(path)
	if !strings.HasPrefix(path, "/") {
		path = "/" + path // Windows drive path
	}
	return (&url.URL{Scheme: "file", Path: path, RawQuery: options.Encode()}).String()
}
