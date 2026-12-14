package db

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"io/fs"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// ErrNotCurrent reports a database OpenCurrent won't open: missing, in the
// middle of a replacement, or on another schema version.
var ErrNotCurrent = errors.New("db: database is not current; start the server once to create or upgrade it")

// OpenCurrent opens the existing server database read-only, holding the same
// lock as Open, so the server can't run at the same time. Unlike Open it never
// creates, upgrades, finishes replacing or changes the permissions of the
// database. Use it for tools that must not change it, such as a dry run.
func OpenCurrent(path string) (*DB, error) {
	return openCurrent(path, false)
}

// OpenCurrentWritable is OpenCurrent for offline tools that write rows, such
// as an importer: it holds the lock and refuses the same databases, but
// opens SQLite for writing the way Open does (WAL, foreign keys, immediate
// transactions). It still never creates, upgrades or replaces the database.
func OpenCurrentWritable(path string) (*DB, error) {
	return openCurrent(path, true)
}

func openCurrent(path string, writable bool) (_ *DB, retErr error) {
	path, err := canonicalPath(path)
	if err != nil {
		return nil, fmt.Errorf("resolve database path: %w", err)
	}
	if _, err := os.Stat(path); err != nil {
		return nil, fmt.Errorf("%w: %w", ErrNotCurrent, err)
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
	if _, err := os.Lstat(installMarker(path)); !errors.Is(err, os.ErrNotExist) {
		return nil, fmt.Errorf("%w: a database replacement is pending", ErrNotCurrent)
	}
	// Check the schema read-only first, so a database that isn't this
	// server's is never opened for writing (which could switch its journal).
	pool, err := OpenForeign(context.Background(), path)
	if err != nil {
		return nil, err
	}
	defer func() {
		if retErr != nil {
			retErr = errors.Join(retErr, pool.Close())
		}
	}()
	if err := checkVersion(pool); err != nil {
		return nil, err
	}
	if writable {
		if err := pool.Close(); err != nil {
			return nil, err
		}
		if pool, err = writablePool(path); err != nil {
			return nil, err
		}
	}
	return &DB{DB: pool, lock: lock}, nil
}

// checkVersion refuses a database on another schema version than this
// server's newest migration, or with tables that aren't this server's.
func checkVersion(pool *sql.DB) error {
	target, err := latestVersion()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	var current int64
	if err := pool.QueryRowContext(ctx, `SELECT coalesce(max(version_id), 0) FROM `+versionTable+` WHERE is_applied = 1`).Scan(&current); err != nil {
		return fmt.Errorf("%w: %w", ErrNotCurrent, err)
	}
	if current != target {
		return fmt.Errorf("%w: schema version %d, this server needs %d", ErrNotCurrent, current, target)
	}
	return checkLayout(ctx, pool)
}

// latestVersion is the number of the newest embedded migration.
func latestVersion() (int64, error) {
	entries, err := fs.ReadDir(migrations, "migrations")
	if err != nil {
		return 0, err
	}
	var latest int64
	for _, e := range entries {
		prefix, _, _ := strings.Cut(e.Name(), "_")
		v, err := strconv.ParseInt(prefix, 10, 64)
		if err != nil {
			return 0, fmt.Errorf("migration %s: %w", e.Name(), err)
		}
		latest = max(latest, v)
	}
	return latest, nil
}

// writablePool opens an existing database for writing with Open's settings.
// mode=rw never creates a missing file.
func writablePool(path string) (*sql.DB, error) {
	pool, err := sql.Open("sqlite", fileURI(path, url.Values{
		"mode":    {"rw"},
		"_pragma": {busyTimeout, "journal_mode(WAL)", "foreign_keys(ON)", "synchronous(FULL)"},
		"_txlock": {"immediate"},
	}))
	if err != nil {
		return nil, fmt.Errorf("open SQLite: %w", err)
	}
	return pool, nil
}

// Snapshot writes a consistent copy of the database to dest, readable only
// by the server's user. dest must not exist: it is created exclusively
// first, because SQLite would otherwise write into an existing empty file.
func (d *DB) Snapshot(ctx context.Context, dest string) (retErr error) {
	f, err := os.OpenFile(dest, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600) //nolint:gosec // a path the caller chose
	if err != nil {
		return err
	}
	defer func() {
		retErr = errors.Join(retErr, f.Close())
		if retErr != nil {
			_ = os.Remove(dest)
		}
	}()
	if _, err := d.ExecContext(ctx, "VACUUM INTO ?", dest); err != nil {
		return err
	}
	return errors.Join(f.Sync(), syncDirectory(filepath.Dir(dest)))
}
