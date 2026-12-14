package db

import (
	"context"
	"database/sql"
	"fmt"
	"io/fs"
	"slices"
)

// layout lists every table's columns in order, as "table.column".
func layout(ctx context.Context, pool *sql.DB) ([]string, error) {
	rows, err := pool.QueryContext(ctx, `SELECT m.name || '.' || p.name
		FROM sqlite_schema m, pragma_table_info(m.name) p
		WHERE m.type = 'table' AND m.name NOT LIKE 'sqlite\_%' ESCAPE '\'
		ORDER BY m.name, p.cid`)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var out []string
	for rows.Next() {
		var col string
		if err := rows.Scan(&col); err != nil {
			return nil, err
		}
		out = append(out, col)
	}
	return out, rows.Err()
}

// expectedLayout is the layout the embedded migrations create, built in an
// in-memory database.
func expectedLayout(ctx context.Context) ([]string, error) {
	source, err := fs.Sub(migrations, "migrations")
	if err != nil {
		return nil, err
	}
	pool, err := sql.Open("sqlite", ":memory:")
	if err != nil {
		return nil, err
	}
	defer func() { _ = pool.Close() }()
	pool.SetMaxOpenConns(1) // each connection has its own in-memory database
	provider, err := migrationProvider(pool, source)
	if err != nil {
		return nil, err
	}
	if _, err := provider.Up(ctx); err != nil {
		return nil, err
	}
	return layout(ctx, pool)
}

// checkLayout refuses a database whose tables and columns are not exactly
// the ones this server's migrations create, such as another program's
// database that happens to use the same migration tool.
func checkLayout(ctx context.Context, pool *sql.DB) error {
	want, err := expectedLayout(ctx)
	if err != nil {
		return fmt.Errorf("build the expected schema: %w", err)
	}
	got, err := layout(ctx, pool)
	if err != nil {
		return fmt.Errorf("%w: %w", ErrNotCurrent, err)
	}
	if !slices.Equal(got, want) {
		return fmt.Errorf("%w: its tables are not this server's", ErrNotCurrent)
	}
	return nil
}
