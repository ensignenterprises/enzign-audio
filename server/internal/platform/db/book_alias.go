package db

import "context"

const canonicalBookID = `SELECT coalesce((SELECT book_id FROM library_book_aliases WHERE id = ?1), ?1)`

// CanonicalBookID resolves a former book ID even when its parts are offline.
func (d *DB) CanonicalBookID(ctx context.Context, id string) (string, error) {
	var canonical string
	err := d.QueryRowContext(ctx, canonicalBookID, id).Scan(&canonical)
	return canonical, err
}
