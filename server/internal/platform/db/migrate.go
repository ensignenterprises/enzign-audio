package db

import (
	"context"
	"database/sql"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"path/filepath"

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

// migrate applies pending migrations. When it snapshots an existing database
// first, it returns the snapshot's path, also on failure, so the caller can
// roll back.
func migrate(ctx context.Context, pool *sql.DB, path string, source fs.FS) (snapshot string, _ error) {
	provider, err := migrationProvider(pool, source)
	if err != nil {
		return "", fmt.Errorf("load SQLite migrations: %w", err)
	}
	sources := provider.ListSources()
	target := sources[len(sources)-1].Version

	// Goose initializes its version table when asked for the current version.
	// Preserve an existing unversioned schema before Goose writes to it.
	var tracked, hasSchema bool
	if err := pool.QueryRowContext(ctx, `SELECT
		EXISTS (SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = ?),
		EXISTS (SELECT 1 FROM sqlite_schema WHERE name <> ? AND name NOT GLOB 'sqlite_*')`,
		versionTable, versionTable).Scan(&tracked, &hasSchema); err != nil {
		return "", fmt.Errorf("inspect SQLite schema: %w", err)
	}
	var current int64
	if tracked {
		current, err = provider.GetDBVersion(ctx)
		if err != nil {
			return "", fmt.Errorf("read SQLite migration version: %w", err)
		}
	}
	if current > target {
		return "", fmt.Errorf("SQLite schema version %d is newer than supported version %d", current, target)
	}
	dir := backupDir(path)
	if target > current && (current > 0 || hasSchema) {
		snapshot, err = snapshotBeforeMigration(ctx, pool, dir, current, target)
		if err != nil {
			return "", fmt.Errorf("snapshot SQLite database before migrating from version %d to %d: %w", current, target, err)
		}
		if err := markPending(dir, snapshot); err != nil {
			return "", fmt.Errorf("record migration rollback point: %w", err)
		}
	}
	if _, err := provider.Up(ctx); err != nil {
		return snapshot, fmt.Errorf("migrate SQLite database: %w", err)
	}
	if snapshot == "" {
		return "", nil
	}
	// Until the marker is gone, the next start would roll this upgrade back.
	// Failing here is safe: nothing has written to the upgraded schema yet.
	if err := clearPending(dir); err != nil {
		return snapshot, fmt.Errorf("finish migration: %w", err)
	}
	// Pruning is housekeeping; the upgrade has already committed.
	_ = pruneSnapshots(dir, filepath.Base(snapshot))
	return "", nil
}
