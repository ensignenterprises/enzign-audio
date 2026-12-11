package remote

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"time"

	"modernc.org/sqlite"
	sqlite3 "modernc.org/sqlite/lib"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"

	"github.com/tailscale/tailcat"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct{ db *db.DB }

// identity is the server's persistent tailcat identity.
type identity struct {
	key    key.NodePrivate
	psk    tailcat.PresharedKey
	region *tailcfg.DERPRegion // nil until a public region is chosen
}

func (s store) hasDevices(ctx context.Context) (found bool, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM devices)`).Scan(&found)
	return found, err
}

func (s store) listDevices(ctx context.Context) ([]Device, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT id, profile_id, name, paired_at_ms
		FROM devices ORDER BY paired_at_ms, id`)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	devices := []Device{}
	for rows.Next() {
		var d Device
		var paired int64
		if err := rows.Scan(&d.ID, &d.ProfileID, &d.Name, &paired); err != nil {
			return nil, err
		}
		d.PairedAt = time.UnixMilli(paired).UTC()
		devices = append(devices, d)
	}
	return devices, rows.Err()
}

// deviceByKey returns the device bound to k, or ErrDeviceNotFound.
func (s store) deviceByKey(ctx context.Context, k key.NodePublic) (Device, error) {
	var d Device
	var paired int64
	err := s.db.QueryRowContext(ctx, `SELECT id, profile_id, name, paired_at_ms
		FROM devices WHERE node_key = ?`, k.String()).Scan(&d.ID, &d.ProfileID, &d.Name, &paired)
	if errors.Is(err, sql.ErrNoRows) {
		return Device{}, ErrDeviceNotFound
	}
	d.PairedAt = time.UnixMilli(paired).UTC()
	return d, err
}

// insertDevice binds k to profileID. It returns ErrAlreadyPaired if k is
// bound already and ErrProfileNotFound if the profile is gone.
func (s store) insertDevice(ctx context.Context, profileID string, k key.NodePublic, name string) (Device, error) {
	d := Device{ID: rand.Text(), ProfileID: profileID, Name: name, PairedAt: time.UnixMilli(time.Now().UnixMilli()).UTC()}
	_, err := s.db.ExecContext(ctx, `INSERT INTO devices (id, profile_id, node_key, name, paired_at_ms)
		VALUES (?, ?, ?, ?, ?)`, d.ID, profileID, k.String(), name, d.PairedAt.UnixMilli())
	if constraint, ok := errors.AsType[*sqlite.Error](err); ok {
		switch constraint.Code() {
		case sqlite3.SQLITE_CONSTRAINT_UNIQUE:
			return Device{}, ErrAlreadyPaired
		case sqlite3.SQLITE_CONSTRAINT_FOREIGNKEY:
			return Device{}, ErrProfileNotFound
		}
	}
	return d, err
}

// deleteDevice removes a device and returns its key.
func (s store) deleteDevice(ctx context.Context, id string) (key.NodePublic, error) {
	var text string
	err := s.db.QueryRowContext(ctx, `DELETE FROM devices WHERE id = ? RETURNING node_key`, id).Scan(&text)
	if errors.Is(err, sql.ErrNoRows) {
		return key.NodePublic{}, ErrDeviceNotFound
	}
	if err != nil {
		return key.NodePublic{}, err
	}
	var k key.NodePublic
	return k, k.UnmarshalText([]byte(text))
}

// identity returns the server's tailcat identity, creating it on first use.
func (s store) identity(ctx context.Context) (identity, error) {
	tx, err := s.db.BeginTx(ctx, nil) // BEGIN IMMEDIATE: one server creates it
	if err != nil {
		return identity{}, err
	}
	defer func() { _ = tx.Rollback() }()
	var priv string
	var psk []byte
	var region sql.NullString
	err = tx.QueryRowContext(ctx, `SELECT node_private, preshared_key, derp_region
		FROM remote_identity WHERE id = 1`).Scan(&priv, &psk, &region)
	if errors.Is(err, sql.ErrNoRows) {
		id := identity{key: key.NewNode(), psk: tailcat.NewPresharedKey()}
		text, err := id.key.MarshalText()
		if err != nil {
			return identity{}, err
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO remote_identity
			(id, node_private, preshared_key, created_at_ms) VALUES (1, ?, ?, ?)`,
			string(text), id.psk[:], time.Now().UnixMilli()); err != nil {
			return identity{}, err
		}
		return id, tx.Commit()
	}
	if err != nil {
		return identity{}, err
	}
	var id identity
	if region.Valid {
		id.region = new(tailcfg.DERPRegion)
		if err := json.Unmarshal([]byte(region.String), id.region); err != nil {
			return identity{}, err
		}
	}
	if err := id.key.UnmarshalText([]byte(priv)); err != nil {
		return identity{}, err
	}
	return id, id.psk.UnmarshalBinary(psk)
}

// saveRegion records the public relay region the server first started in.
func (s store) saveRegion(ctx context.Context, region *tailcfg.DERPRegion) error {
	data, err := json.Marshal(region)
	if err != nil {
		return err
	}
	_, err = s.db.ExecContext(ctx, `UPDATE remote_identity SET derp_region = ?
		WHERE id = 1 AND derp_region IS NULL`, string(data))
	return err
}
