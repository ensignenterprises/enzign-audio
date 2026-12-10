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
	"strings"
	"time"

	"github.com/gofrs/flock"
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

func open(path string, source fs.FS) (_ *DB, retErr error) {
	path, err := filepath.Abs(path)
	if err != nil {
		return nil, fmt.Errorf("resolve database path: %w", err)
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return nil, fmt.Errorf("create database directory: %w", err)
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
	if err := migrate(ctx, pool, path, source); err != nil {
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

func fileURI(path string, options url.Values) string {
	path = filepath.ToSlash(path)
	if !strings.HasPrefix(path, "/") {
		path = "/" + path // Windows drive path
	}
	return (&url.URL{Scheme: "file", Path: path, RawQuery: options.Encode()}).String()
}
