package db

import (
	"context"
	"database/sql"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"os"

	"github.com/pressly/goose/v3"
)

const versionTable = "goose_db_version"

func migrationProvider(pool *sql.DB, source fs.FS) (*goose.Provider, error) {
	return goose.NewProvider(goose.DialectSQLite3, pool, source,
		goose.WithTableName(versionTable),
		goose.WithDisableGlobalRegistry(true),
		goose.WithSlog(slog.New(slog.NewTextHandler(io.Discard, nil))),
	)
}

// migrate applies pending migrations. Before changing an existing database
// it snapshots it as a pending install, which stays recorded until the
// migration commits. On failure it reports whether that install should be
// finished to roll back.
func migrate(ctx context.Context, pool *sql.DB, path string, source fs.FS) (rollBack bool, _ error) {
	provider, err := migrationProvider(pool, source)
	if err != nil {
		return false, fmt.Errorf("load SQLite migrations: %w", err)
	}
	sources := provider.ListSources()
	target := sources[len(sources)-1].Version

	current, hasSchema, err := inspectSchema(ctx, pool, provider)
	if err != nil {
		return false, err
	}
	if current > target {
		return false, fmt.Errorf("SQLite schema version %d is newer than supported version %d", current, target)
	}
	var staged string
	if target > current && (current > 0 || hasSchema) {
		staged, err = snapshotBeforeMigration(ctx, pool, path, current, target)
		if err != nil {
			return false, fmt.Errorf("snapshot SQLite database before migrating from version %d to %d: %w", current, target, err)
		}
		if err := markInstall(path, staged); err != nil {
			_ = os.Remove(staged)
			return false, fmt.Errorf("record migration rollback point: %w", err)
		}
	}
	if _, err := provider.Up(ctx); err != nil {
		return staged != "", fmt.Errorf("migrate SQLite database: %w", err)
	}
	if staged == "" {
		return false, nil
	}
	// Until the install is cleared, the next start would roll this upgrade
	// back. Failing here is safe: nothing has written to the new schema yet.
	if err := clearInstall(path); err != nil {
		return true, fmt.Errorf("finish migration: %w", err)
	}
	_ = archiveSnapshot(staged, path)
	return false, nil
}

func inspectSchema(ctx context.Context, pool *sql.DB, provider *goose.Provider) (version int64, hasSchema bool, _ error) {
	// Goose initializes its version table when asked for the current version.
	// Check for the table first to inspect an unversioned database safely.
	var tracked bool
	if err := pool.QueryRowContext(ctx, `SELECT
		EXISTS (SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = ?),
		EXISTS (SELECT 1 FROM sqlite_schema WHERE name <> ? AND name NOT GLOB 'sqlite_*')`,
		versionTable, versionTable).Scan(&tracked, &hasSchema); err != nil {
		return 0, false, fmt.Errorf("inspect SQLite schema: %w", err)
	}
	if tracked {
		current, err := provider.GetDBVersion(ctx)
		if err != nil {
			return 0, false, fmt.Errorf("read SQLite migration version: %w", err)
		}
		version = current
	}
	return version, hasSchema, nil
}
