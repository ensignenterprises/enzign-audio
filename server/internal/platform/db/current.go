package db

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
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
func OpenCurrent(path string) (_ *DB, retErr error) {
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
	pool, err := OpenForeign(context.Background(), path)
	if err != nil {
		return nil, err
	}
	defer func() {
		if retErr != nil {
			retErr = errors.Join(retErr, pool.Close())
		}
	}()
	target, err := latestVersion()
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	var current int64
	if err := pool.QueryRowContext(ctx, `SELECT coalesce(max(version_id), 0) FROM `+versionTable+` WHERE is_applied = 1`).Scan(&current); err != nil {
		return nil, fmt.Errorf("%w: %w", ErrNotCurrent, err)
	}
	if current != target {
		return nil, fmt.Errorf("%w: schema version %d, this server needs %d", ErrNotCurrent, current, target)
	}
	return &DB{DB: pool, lock: lock}, nil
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
