package db

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"io/fs"
	"net/url"
	"os"
	"time"
)

// OpenReadOnly takes the server's exclusive database lock and opens an
// existing database for inspection without migrating or recovering it.
func OpenReadOnly(path string) (_ *DB, retErr error) {
	path, err := canonicalPath(path)
	if err != nil {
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
	if info, err := os.Stat(installMarker(path)); err == nil && info.Size() > 0 {
		return nil, errors.New("SQLite database replacement is pending; start the server to finish recovery before inspecting")
	} else if err != nil && !errors.Is(err, fs.ErrNotExist) {
		return nil, fmt.Errorf("check for a pending database replacement: %w", err)
	}

	pool, err := sql.Open("sqlite", fileURI(path, url.Values{"mode": {"ro"}, "_pragma": {busyTimeout}}))
	if err != nil {
		return nil, fmt.Errorf("open read-only SQLite: %w", err)
	}
	defer func() {
		if retErr != nil {
			retErr = errors.Join(retErr, pool.Close())
		}
	}()

	source, err := fs.Sub(migrations, "migrations")
	if err != nil {
		return nil, err
	}
	provider, err := migrationProvider(pool, source)
	if err != nil {
		return nil, fmt.Errorf("load SQLite migrations: %w", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	current, _, err := inspectSchema(ctx, pool, provider)
	if err != nil {
		return nil, err
	}
	sources := provider.ListSources()
	target := sources[len(sources)-1].Version
	if current != target {
		return nil, fmt.Errorf("SQLite schema version %d does not match binary version %d; use a matching installation to inspect this database", current, target)
	}
	return &DB{DB: pool, lock: lock}, nil
}
