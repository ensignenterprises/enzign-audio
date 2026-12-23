// Package placement remembers which files were moved between music and stories.
package placement

import (
	"context"
	"database/sql"
	"errors"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// Placement is where a file was moved to. It is empty for a file that is
// still on the shelf of its library folder.
type Placement struct {
	Kind config.LibraryKind
	// Story is shared by the parts of one story, and empty for a single file.
	Story string
}

// Get returns the placement of a file.
func Get(ctx context.Context, tx *sql.Tx, rootID, path string) (p Placement, err error) {
	err = tx.QueryRowContext(ctx, `SELECT kind, story FROM library_placements WHERE root_id = ? AND relative_path = ?`,
		rootID, path).Scan(&p.Kind, &p.Story)
	if errors.Is(err, sql.ErrNoRows) {
		return Placement{}, nil
	}
	return p, err
}

// Set stores the placement of a file, or forgets it if p is empty.
func Set(ctx context.Context, tx *sql.Tx, rootID, path string, p Placement) error {
	if p == (Placement{}) {
		_, err := tx.ExecContext(ctx, `DELETE FROM library_placements WHERE root_id = ? AND relative_path = ?`, rootID, path)
		return err
	}
	_, err := tx.ExecContext(ctx, `INSERT INTO library_placements (root_id, relative_path, kind, story) VALUES (?, ?, ?, ?)
		ON CONFLICT (root_id, relative_path) DO UPDATE SET kind = excluded.kind, story = excluded.story`,
		rootID, path, p.Kind, p.Story)
	return err
}
