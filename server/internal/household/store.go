package household

import (
	"context"
	"database/sql"
	"errors"
	"strings"
	"time"

	"modernc.org/sqlite"
	sqlite3 "modernc.org/sqlite/lib"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct {
	db *db.DB
}

func (s store) bootstrap(ctx context.Context, p apigen.Profile, device credential, deliver func() error) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	var id string
	err = tx.QueryRowContext(ctx, `
		INSERT INTO profiles (id, display_name, role)
		SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM profiles)
		RETURNING id`, p.Id, p.DisplayName, p.Role).Scan(&id)
	if errors.Is(err, sql.ErrNoRows) {
		return alreadyInitialized{}
	}
	if err != nil {
		return err
	}
	if err := insertDevice(ctx, tx, device); err != nil {
		return err
	}
	if err := deliver(); err != nil {
		return err
	}
	return tx.Commit()
}

func (s store) issueDevice(ctx context.Context, device credential, deliver func() error) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if err := insertDevice(ctx, tx, device); err != nil {
		return err
	}
	if err := deliver(); err != nil {
		return err
	}
	return tx.Commit()
}

// WithAdmin runs an in-memory admin operation while holding SQLite's write
// lock. The action must check ctx before changing state.
func (s *Service) WithAdmin(ctx context.Context, action func() error) error {
	// Cancellation must not release SQLite's lock while the action is still
	// waiting to register the scan. The recheck still uses the request context.
	tx, err := s.store.beginAdmin(ctx, context.WithoutCancel(ctx), false)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	return action()
}

func (s store) writeAsAdmin(ctx context.Context, write func(*sql.Tx) error) error {
	tx, err := s.beginAdmin(ctx, ctx, false)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if err := write(tx); err != nil {
		return err
	}
	return tx.Commit()
}

func readAsAdmin[T any](ctx context.Context, s store, read func(context.Context, rowsQuerier) ([]T, error)) ([]T, error) {
	tx, err := s.beginAdmin(ctx, ctx, true)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	return read(ctx, tx)
}

func (s store) beginAdmin(ctx, txCtx context.Context, readOnly bool) (*sql.Tx, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	proof, ok := ctx.Value(deviceProofKey{}).(deviceProof)
	if !ok {
		return nil, AdminRequired{}
	}
	tx, err := s.db.BeginTx(txCtx, &sql.TxOptions{ReadOnly: readOnly})
	if err != nil {
		return nil, err
	}
	profile, hash, _, err := activeCredential(ctx, tx, proof.id)
	if err == nil && profile.Role == apigen.Admin && proof.matches(hash) {
		return tx, nil
	}
	_ = tx.Rollback()
	if _, invalid := errors.AsType[InvalidCredential](err); invalid || err == nil {
		return nil, AdminRequired{}
	}
	return nil, err
}

func (s store) createProfile(ctx context.Context, p apigen.Profile) error {
	return s.writeAsAdmin(ctx, func(tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `INSERT INTO profiles (id, display_name, role) VALUES (?, ?, ?)`,
			p.Id, p.DisplayName, p.Role)
		return err
	})
}

type rowsQuerier interface {
	QueryContext(context.Context, string, ...any) (*sql.Rows, error)
}

func listProfiles(ctx context.Context, q rowsQuerier) ([]apigen.Profile, error) {
	rows, err := q.QueryContext(ctx, `SELECT id, display_name, role FROM profiles ORDER BY display_name COLLATE NOCASE, id`)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	profiles := make([]apigen.Profile, 0)
	for rows.Next() {
		var p apigen.Profile
		if err := rows.Scan(&p.Id, &p.DisplayName, &p.Role); err != nil {
			return nil, err
		}
		profiles = append(profiles, p)
	}
	return profiles, rows.Err()
}

func (s store) updateProfile(ctx context.Context, id string, input apigen.UpdateProfile) (apigen.Profile, error) {
	var p apigen.Profile
	err := s.writeAsAdmin(ctx, func(tx *sql.Tx) error {
		err := tx.QueryRowContext(ctx, `
			UPDATE profiles SET display_name = coalesce(?, display_name), role = coalesce(?, role)
			WHERE id = ? RETURNING id, display_name, role`, input.DisplayName, input.Role, id).
			Scan(&p.Id, &p.DisplayName, &p.Role)
		return householdWriteError(err, "Profile")
	})
	return p, err
}

func (s store) deleteProfile(ctx context.Context, id string) error {
	return s.writeAsAdmin(ctx, func(tx *sql.Tx) error {
		err := tx.QueryRowContext(ctx, `DELETE FROM profiles WHERE id = ? RETURNING id`, id).Scan(&id)
		return householdWriteError(err, "Profile")
	})
}

func householdWriteError(err error, entity notFound) error {
	if errors.Is(err, sql.ErrNoRows) {
		return entity
	}
	if failure, ok := errors.AsType[*sqlite.Error](err); ok &&
		failure.Code() == sqlite3.SQLITE_CONSTRAINT_TRIGGER && strings.Contains(failure.Error(), "last household administrator") {
		return lastAdmin{}
	}
	return err
}

type rowQuerier interface {
	QueryRowContext(context.Context, string, ...any) *sql.Row
}

func insertDevice(ctx context.Context, q rowQuerier, d credential) error {
	var id string
	err := q.QueryRowContext(ctx, `
		INSERT INTO devices (id, profile_id, name, token_hash)
		SELECT ?, id, ?, ? FROM profiles WHERE id = ? RETURNING id`,
		d.id, d.name, d.hash[:], d.profileID).Scan(&id)
	if errors.Is(err, sql.ErrNoRows) {
		return notFound("Profile")
	}
	return err
}

func listDevices(ctx context.Context, q rowsQuerier) ([]apigen.Device, error) {
	rows, err := q.QueryContext(ctx, `SELECT id, profile_id, name, last_seen_at, revoked_at FROM devices ORDER BY name COLLATE NOCASE, id`)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	devices := make([]apigen.Device, 0)
	for rows.Next() {
		var d apigen.Device
		var seen, revoked sql.NullInt64
		if err := rows.Scan(&d.Id, &d.ProfileId, &d.Name, &seen, &revoked); err != nil {
			return nil, err
		}
		d.LastSeenAt, d.RevokedAt = timestamp(seen), timestamp(revoked)
		devices = append(devices, d)
	}
	return devices, rows.Err()
}

func (s store) revokeDevice(ctx context.Context, id string, now int64) error {
	return s.writeAsAdmin(ctx, func(tx *sql.Tx) error {
		err := tx.QueryRowContext(ctx, `UPDATE devices SET revoked_at = coalesce(revoked_at, ?) WHERE id = ? RETURNING id`,
			now, id).Scan(&id)
		return householdWriteError(err, "Device")
	})
}

func activeCredential(ctx context.Context, q rowQuerier, id string) (apigen.Profile, []byte, *time.Time, error) {
	var p apigen.Profile
	var hash []byte
	var seen sql.NullInt64
	err := q.QueryRowContext(ctx, `
		SELECT p.id, p.display_name, p.role, d.token_hash, d.last_seen_at
		FROM devices d JOIN profiles p ON p.id = d.profile_id
		WHERE d.id = ? AND d.revoked_at IS NULL`, id).Scan(&p.Id, &p.DisplayName, &p.Role, &hash, &seen)
	if errors.Is(err, sql.ErrNoRows) {
		return apigen.Profile{}, nil, nil, InvalidCredential{}
	}
	return p, hash, timestamp(seen), err
}

func (s store) markSeen(ctx context.Context, id string, now, cutoff int64) {
	s.db.ExecBestEffort(ctx, `
		UPDATE devices SET last_seen_at = ? WHERE id = ? AND revoked_at IS NULL
		AND (last_seen_at IS NULL OR last_seen_at <= ?)`, now, id, cutoff)
}

func timestamp(seconds sql.NullInt64) *time.Time {
	if !seconds.Valid {
		return nil
	}
	value := time.Unix(seconds.Int64, 0).UTC()
	return &value
}
