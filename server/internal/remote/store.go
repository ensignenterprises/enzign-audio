package remote

import (
	"cmp"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"database/sql"
	"encoding/json"
	"errors"
	"time"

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

func (s store) hasRemoteDevices(ctx context.Context) (found bool, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM devices WHERE node_key IS NOT NULL)`).Scan(&found)
	return found, err
}

// deviceColumns are the columns scanDevice reads, in order.
const deviceColumns = `id, profile_id, name, paired_at_ms, node_key, approved_at_ms IS NOT NULL`

// pendingCutoff is the pairing time before which pending devices are expired.
func pendingCutoff(now time.Time) int64 { return now.Add(-PendingTTL).UnixMilli() }

func (s store) listDevices(ctx context.Context, now time.Time) ([]Device, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT `+deviceColumns+` FROM devices
		WHERE approved_at_ms IS NOT NULL OR paired_at_ms >= ? ORDER BY paired_at_ms, id`, pendingCutoff(now))
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	devices := []Device{}
	for rows.Next() {
		d, err := scanDevice(rows)
		if err != nil {
			return nil, err
		}
		devices = append(devices, d)
	}
	return devices, rows.Err()
}

// profileDevices returns the IDs of the devices paired with a profile.
func (s store) profileDevices(ctx context.Context, profileID string) ([]string, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT id FROM devices WHERE profile_id = ? ORDER BY id`, profileID)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var ids []string
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			return nil, err
		}
		ids = append(ids, id)
	}
	return ids, rows.Err()
}

// deviceByKey returns the device bound to k, pending or approved, or
// ErrDeviceNotFound. Expired pending devices are not found.
func (s store) deviceByKey(ctx context.Context, k key.NodePublic) (Device, error) {
	return scanOne(s.db.QueryRowContext(ctx, `SELECT `+deviceColumns+` FROM devices
		WHERE node_key = ? AND (approved_at_ms IS NOT NULL OR paired_at_ms >= ?)`, k.String(), pendingCutoff(time.Now())))
}

func (s store) deviceByDigest(ctx context.Context, digest [32]byte) (Device, error) {
	return scanOne(s.db.QueryRowContext(ctx, `SELECT `+deviceColumns+` FROM devices
		WHERE lan_digest = ? AND (approved_at_ms IS NOT NULL OR paired_at_ms >= ?)`, digest[:], pendingCutoff(time.Now())))
}

// replaceEmbeddedCredential keeps one approved device in the app's separate
// database and rotates its bearer at each start, even after a process kill.
func (s store) replaceEmbeddedCredential(ctx context.Context, profileID string, digest []byte) error {
	now := time.Now().UnixMilli()
	_, err := s.db.ExecContext(ctx, `INSERT INTO devices (id, profile_id, name, paired_at_ms, lan_digest, approved_at_ms)
		VALUES (?, ?, 'This device', ?, ?, ?) ON CONFLICT (id) DO UPDATE SET
		profile_id = excluded.profile_id, lan_digest = excluded.lan_digest,
		paired_at_ms = excluded.paired_at_ms, approved_at_ms = excluded.approved_at_ms`,
		embeddedDeviceID, profileID, now, digest, now)
	return err
}

type scanner interface{ Scan(dest ...any) error }

func scanOne(row *sql.Row) (Device, error) {
	d, err := scanDevice(row)
	if errors.Is(err, sql.ErrNoRows) {
		return Device{}, ErrDeviceNotFound
	}
	return d, err
}

func scanDevice(row scanner) (Device, error) {
	var d Device
	var paired int64
	var nodeKey sql.NullString
	if err := row.Scan(&d.ID, &d.ProfileID, &d.Name, &paired, &nodeKey, &d.Approved); err != nil {
		return Device{}, err
	}
	d.PairedAt = time.UnixMilli(paired).UTC()
	if nodeKey.Valid {
		if err := d.Key.UnmarshalText([]byte(nodeKey.String)); err != nil {
			return Device{}, err
		}
	}
	return d, nil
}

// approveDevice approves a pending device. Approving an approved device
// succeeds; an unknown or expired one is ErrDeviceNotFound.
func (s store) approveDevice(ctx context.Context, id string, now time.Time) error {
	res, err := s.db.ExecContext(ctx, `UPDATE devices SET approved_at_ms = coalesce(approved_at_ms, ?)
		WHERE id = ? AND (approved_at_ms IS NOT NULL OR paired_at_ms >= ?)`, now.UnixMilli(), id, pendingCutoff(now))
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil || n == 0 {
		return cmp.Or(err, error(ErrDeviceNotFound))
	}
	return nil
}

// deleteExpired removes pending devices older than PendingTTL, so their
// keys and credentials can never be approved or used.
func (s store) deleteExpired(ctx context.Context, now time.Time) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM devices
		WHERE approved_at_ms IS NULL AND paired_at_ms < ?`, pendingCutoff(now))
	return err
}

// insertDevice binds the available transport credentials to one profile.
// Unless approved, the device waits for an admin's approval.
// home is the address a device paired only for home use knows, else empty.
func (s store) insertDevice(ctx context.Context, profileID string, k key.NodePublic, name string, digest []byte, approved bool, home string) (Device, error) {
	if err := s.deleteExpired(ctx, time.Now()); err != nil { // frees the key of an expired request
		return Device{}, err
	}
	d := Device{ID: rand.Text(), ProfileID: profileID, Name: name, PairedAt: time.UnixMilli(time.Now().UnixMilli()).UTC(), Key: k, Approved: approved}
	var nodeKey, lanDigest, approvedAt, homeAddress any
	if home != "" {
		homeAddress = home
	}
	if !k.IsZero() {
		nodeKey = k.String()
	}
	if digest != nil {
		lanDigest = digest
	}
	if approved {
		approvedAt = d.PairedAt.UnixMilli()
	}
	var id string
	err := s.db.QueryRowContext(ctx, `INSERT INTO devices (id, profile_id, node_key, name, paired_at_ms, lan_digest, approved_at_ms, home_address)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (node_key) DO NOTHING RETURNING id`,
		d.ID, profileID, nodeKey, name, d.PairedAt.UnixMilli(), lanDigest, approvedAt, homeAddress).Scan(&id)
	if errors.Is(err, sql.ErrNoRows) {
		return Device{}, ErrAlreadyPaired
	}
	if db.IsForeignKeyConstraint(err) {
		return Device{}, ErrProfileNotFound
	}
	return d, err
}

func (s store) homeMoved(ctx context.Context, now string) (moved bool, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM devices
		WHERE node_key IS NULL AND home_address NOT IN ('', ?))`, now).Scan(&moved)
	return moved, err
}

func (s store) forgetOldHomes(ctx context.Context, now string) error {
	_, err := s.db.ExecContext(ctx, `UPDATE devices SET home_address = ''
		WHERE node_key IS NULL AND home_address <> ?`, now)
	return err
}

func (s store) noteHome(ctx context.Context, now string) error {
	_, err := s.db.ExecContext(ctx, `UPDATE devices SET home_address = ?
		WHERE node_key IS NULL AND home_address IS NULL`, now)
	return err
}

// deleteDevice removes a device and returns its tailcat key, if it has one.
func (s store) deleteDevice(ctx context.Context, id string) (key.NodePublic, error) {
	var text sql.NullString
	err := s.db.QueryRowContext(ctx, `DELETE FROM devices WHERE id = ? RETURNING node_key`, id).Scan(&text)
	if errors.Is(err, sql.ErrNoRows) {
		return key.NodePublic{}, ErrDeviceNotFound
	}
	if err != nil || !text.Valid {
		return key.NodePublic{}, err
	}
	var k key.NodePublic
	err = k.UnmarshalText([]byte(text.String))
	return k, err
}

// lanKey returns the durable TLS key, creating it on first use.
func (s store) lanKey(ctx context.Context) (*ecdsa.PrivateKey, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()

	var der []byte
	err = tx.QueryRowContext(ctx, `SELECT private_key FROM lan_identity WHERE id = 1`).Scan(&der)
	if errors.Is(err, sql.ErrNoRows) {
		k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return nil, err
		}
		der, err = x509.MarshalECPrivateKey(k)
		if err != nil {
			return nil, err
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO lan_identity (id, private_key) VALUES (1, ?)`, der); err != nil {
			return nil, err
		}
		return k, tx.Commit()
	}
	if err != nil {
		return nil, err
	}
	return x509.ParseECPrivateKey(der)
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
