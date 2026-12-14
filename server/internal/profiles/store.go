package profiles

import (
	"context"
	"crypto/rand"
	"database/sql"
	"errors"
	"time"

	"modernc.org/sqlite"
	sqlite3 "modernc.org/sqlite/lib"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct{ db *db.DB }

type writeTx struct{ tx *sql.Tx }

func (s store) write(ctx context.Context, fn func(writeTx) error) error {
	// db.Open configures BEGIN IMMEDIATE so another writer cannot change the
	// profile set between a policy check and the write it protects.
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if err := fn(writeTx{tx: tx}); err != nil {
		return err
	}
	return tx.Commit()
}

const profileColumns = `id, display_name, role, created_at_ms, updated_at_ms`

func (s store) list(ctx context.Context) ([]Profile, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT `+profileColumns+` FROM profiles ORDER BY name_key`)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	profiles := []Profile{}
	for rows.Next() {
		p, err := scanProfile(rows)
		if err != nil {
			return nil, err
		}
		profiles = append(profiles, p)
	}
	return profiles, rows.Err()
}

func (s store) get(ctx context.Context, id string) (Profile, error) {
	return scanProfile(s.db.QueryRowContext(ctx, `SELECT `+profileColumns+` FROM profiles WHERE id = ?`, id))
}

func (s store) getByKey(ctx context.Context, key string) (Profile, error) {
	return scanProfile(s.db.QueryRowContext(ctx, `SELECT `+profileColumns+` FROM profiles WHERE name_key = ?`, key))
}

func (s store) rename(ctx context.Context, id, name string) (Profile, error) {
	return scanProfile(s.db.QueryRowContext(ctx, `UPDATE profiles
		SET display_name = ?, name_key = ?, updated_at_ms = max(updated_at_ms, ?)
		WHERE id = ? RETURNING `+profileColumns, name, nameKey(name), time.Now().UnixMilli(), id))
}

func (w writeTx) hasProfiles(ctx context.Context) (found bool, err error) {
	err = w.tx.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM profiles)`).Scan(&found)
	return found, err
}

func (w writeTx) hasAdmin(ctx context.Context) (found bool, err error) {
	err = w.tx.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM profiles WHERE role = 'admin')`).Scan(&found)
	return found, err
}

func (w writeTx) isLastAdmin(ctx context.Context, id string) (last bool, err error) {
	err = w.tx.QueryRowContext(ctx, `SELECT
		EXISTS (SELECT 1 FROM profiles WHERE id = ? AND role = 'admin') AND
		NOT EXISTS (SELECT 1 FROM profiles WHERE id <> ? AND role = 'admin')`, id, id).Scan(&last)
	return last, err
}

func (w writeTx) insert(ctx context.Context, name string, role Role) (Profile, error) {
	return w.insertAt(ctx, name, role, time.Now())
}

// insertAt creates a profile that was created at createdAt elsewhere, such
// as in Local Audio. It is updated now.
func (w writeTx) insertAt(ctx context.Context, name string, role Role, createdAt time.Time) (Profile, error) {
	now := time.Now().UnixMilli()
	return scanProfile(w.tx.QueryRowContext(ctx, `INSERT INTO profiles
		(id, display_name, name_key, role, created_at_ms, updated_at_ms)
		VALUES (?, ?, ?, ?, ?, ?) RETURNING `+profileColumns, rand.Text(), name, nameKey(name), role, min(createdAt.UnixMilli(), now), now))
}

func (w writeTx) getByKey(ctx context.Context, key string) (Profile, error) {
	return scanProfile(w.tx.QueryRowContext(ctx, `SELECT `+profileColumns+` FROM profiles WHERE name_key = ?`, key))
}

func (w writeTx) setRole(ctx context.Context, id string, role Role) (Profile, error) {
	return scanProfile(w.tx.QueryRowContext(ctx, `UPDATE profiles
		SET role = ?, updated_at_ms = max(updated_at_ms, ?) WHERE id = ? RETURNING `+profileColumns,
		role, time.Now().UnixMilli(), id))
}

func (w writeTx) delete(ctx context.Context, id string) error {
	err := w.tx.QueryRowContext(ctx, `DELETE FROM profiles WHERE id = ? RETURNING id`, id).Scan(&id)
	if errors.Is(err, sql.ErrNoRows) {
		return ErrNotFound
	}
	return err
}

func scanProfile(row interface{ Scan(...any) error }) (Profile, error) {
	var p Profile
	var created, updated int64
	if err := row.Scan(&p.ID, &p.DisplayName, &p.Role, &created, &updated); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return Profile{}, ErrNotFound
		}
		var constraint *sqlite.Error
		if errors.As(err, &constraint) && constraint.Code() == sqlite3.SQLITE_CONSTRAINT_UNIQUE {
			return Profile{}, ErrDuplicateName
		}
		return Profile{}, err
	}
	p.CreatedAt = time.UnixMilli(created).UTC()
	p.UpdatedAt = time.UnixMilli(updated).UTC()
	return p, nil
}
