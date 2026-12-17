package library

import (
	"context"
	"crypto/rand"
	"database/sql"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// configure makes the start-up roots managed, drops managed roots that are no
// longer configured and keeps roots added from an app. A start-up root takes
// over an app-added row for the same path; a different kind replaces it, and
// an app-added root inside or around a start-up root is dropped.
// It returns managed roots in configured order, then app-added roots.
func (s store) configure(ctx context.Context, roots []config.LibraryRoot) ([]root, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	existing, err := listRoots(ctx, tx)
	if err != nil {
		return nil, err
	}
	active := make([]root, 0, len(roots)+len(existing))
	keep := make(map[string]bool, len(roots))
	removed := false
	for _, cfg := range roots {
		r := root{LibraryRoot: cfg, managed: true}
		err := tx.QueryRowContext(ctx, `INSERT INTO library_roots (id, path, kind, source) VALUES (?, ?, ?, ?)
			ON CONFLICT (path, kind) DO UPDATE SET source = excluded.source RETURNING id`,
			rand.Text(), cfg.Path, cfg.Kind, sourceConfig).Scan(&r.id)
		if err != nil {
			return nil, err
		}
		keep[r.id] = true
		active = append(active, r)
	}
	for _, old := range existing {
		switch {
		case keep[old.id]:
		case old.managed || overlapsConfigured(roots, old.Path):
			if err := deleteRoot(ctx, tx, old.id); err != nil {
				return nil, err
			}
			removed = true
		default:
			active = append(active, old)
		}
	}
	if removed {
		if err := pruneGroups(ctx, tx); err != nil {
			return nil, err
		}
	}
	return active, tx.Commit()
}

func listRoots(ctx context.Context, tx *sql.Tx) ([]root, error) {
	return queryRows(ctx, tx, func(row scanner) (r root, err error) {
		var source string
		err = row.Scan(&r.id, &r.Path, &r.Kind, &source)
		r.managed = source == sourceConfig
		return r, err
	}, `SELECT id, path, kind, source FROM library_roots ORDER BY rowid`)
}

func deleteRoot(ctx context.Context, tx *sql.Tx, id string) error {
	_, err := tx.ExecContext(ctx, `DELETE FROM library_roots WHERE id = ?`, id)
	return err
}

// addRoot stores an app-added root.
func (s store) addRoot(ctx context.Context, cfg config.LibraryRoot) (root, error) {
	r := root{LibraryRoot: cfg, id: rand.Text()}
	_, err := s.db.ExecContext(ctx, `INSERT INTO library_roots (id, path, kind, source) VALUES (?, ?, ?, ?)`,
		r.id, cfg.Path, cfg.Kind, sourceOwner)
	return r, err
}

// removeRoot deletes an app-added root with its catalog entries.
func (s store) removeRoot(ctx context.Context, id string) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	res, err := tx.ExecContext(ctx, `DELETE FROM library_roots WHERE id = ? AND source = ?`, id, sourceOwner)
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil {
		return err
	} else if n == 0 {
		return errNotFound
	}
	if err := pruneGroups(ctx, tx); err != nil {
		return err
	}
	return tx.Commit()
}
