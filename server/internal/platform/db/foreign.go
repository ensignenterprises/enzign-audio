package db

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/url"
	"path/filepath"
)

// ErrDamaged reports a foreign database that fails SQLite's quick check.
var ErrDamaged = errors.New("db: database is damaged")

// OpenForeign opens a SQLite database read-only, such as another program's
// database being imported or the server's own for a dry run. It applies no
// migrations, checks the file with quick_check, and never writes to it.
func OpenForeign(ctx context.Context, path string) (_ *sql.DB, retErr error) {
	path, err := filepath.Abs(path)
	if err != nil {
		return nil, fmt.Errorf("resolve database path: %w", err)
	}
	pool, err := sql.Open("sqlite", fileURI(path, url.Values{"mode": {"ro"}, "_pragma": {busyTimeout, "foreign_keys(OFF)"}}))
	if err != nil {
		return nil, fmt.Errorf("open SQLite: %w", err)
	}
	defer func() {
		if retErr != nil {
			retErr = errors.Join(retErr, pool.Close())
		}
	}()
	pool.SetMaxOpenConns(1)
	var result string
	if err := pool.QueryRowContext(ctx, "PRAGMA quick_check").Scan(&result); err != nil {
		return nil, fmt.Errorf("check database: %w", err)
	}
	if result != "ok" {
		return nil, fmt.Errorf("%w: %s", ErrDamaged, result)
	}
	if _, err := pool.ExecContext(ctx, "PRAGMA query_only = 1"); err != nil {
		return nil, err
	}
	return pool, nil
}
