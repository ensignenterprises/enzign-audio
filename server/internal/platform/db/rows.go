package db

import (
	"context"
	"database/sql"
)

// QueryRows scans all rows and closes the result set.
func QueryRows[T any](ctx context.Context, q Querier, read func(Scanner) (T, error), query string, args ...any) ([]T, error) {
	rows, err := q.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	result := make([]T, 0)
	for rows.Next() {
		item, err := read(rows)
		if err != nil {
			return nil, err
		}
		result = append(result, item)
	}
	return result, rows.Err()
}

// Querier is the read interface shared by a database and a transaction.
type Querier interface {
	QueryContext(context.Context, string, ...any) (*sql.Rows, error)
}

// Scanner reads a row into its destination columns.
type Scanner interface{ Scan(...any) error }
