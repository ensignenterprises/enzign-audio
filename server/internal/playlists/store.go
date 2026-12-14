package playlists

import (
	"context"
	"crypto/rand"
	"database/sql"
	"errors"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct{ db *db.DB }

func newID() string { return rand.Text() }

const playlistColumns = `id, name, (SELECT count(*) FROM playlist_items WHERE playlist_id = playlists.id),
	created_at_ms, updated_at_ms`

func (s store) list(ctx context.Context, profileID string) ([]Playlist, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT `+playlistColumns+` FROM playlists
		WHERE profile_id = ? ORDER BY name COLLATE NOCASE, id`, profileID)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	list := []Playlist{}
	for rows.Next() {
		p, err := scanPlaylist(rows)
		if err != nil {
			return nil, err
		}
		list = append(list, p)
	}
	return list, rows.Err()
}

func (s store) get(ctx context.Context, profileID, id string) (Playlist, []Item, error) {
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return Playlist{}, nil, err
	}
	defer func() { _ = tx.Rollback() }()
	return read(ctx, tx, profileID, id)
}

func (s store) create(ctx context.Context, profileID, name string, trackIDs []string, now time.Time) (string, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback() }()
	id := newID()
	if _, err := tx.ExecContext(ctx, `INSERT INTO playlists (id, profile_id, name, created_at_ms, updated_at_ms)
		VALUES (?, ?, ?, ?, ?)`, id, profileID, name, now.UnixMilli(), now.UnixMilli()); err != nil {
		return "", err
	}
	items := make([]Item, len(trackIDs))
	for i, track := range trackIDs {
		items[i] = Item{ID: newID(), TrackID: track, AddedAt: now}
	}
	if err := writeItems(ctx, tx, id, items); err != nil {
		return "", err
	}
	return id, tx.Commit()
}

func (s store) rename(ctx context.Context, profileID, id, name string, now time.Time) (Playlist, error) {
	p, err := scanPlaylist(s.db.QueryRowContext(ctx, `UPDATE playlists SET name = ?, updated_at_ms = max(updated_at_ms, ?)
		WHERE id = ? AND profile_id = ? RETURNING `+playlistColumns, name, now.UnixMilli(), id, profileID))
	if errors.Is(err, sql.ErrNoRows) {
		return Playlist{}, ErrNotFound
	}
	return p, err
}

func (s store) delete(ctx context.Context, profileID, id string) error {
	err := s.db.QueryRowContext(ctx, `DELETE FROM playlists WHERE id = ? AND profile_id = ? RETURNING id`, id, profileID).Scan(&id)
	if errors.Is(err, sql.ErrNoRows) {
		return ErrNotFound
	}
	return err
}

// edit applies change to the playlist's items and rewrites their order in
// one write transaction, so concurrent edits apply one after the other.
func (s store) edit(ctx context.Context, profileID, id string, change func([]Item) ([]Item, error), now time.Time) (Playlist, []Item, error) {
	tx, err := s.db.BeginTx(ctx, nil) // BEGIN IMMEDIATE
	if err != nil {
		return Playlist{}, nil, err
	}
	defer func() { _ = tx.Rollback() }()
	_, items, err := read(ctx, tx, profileID, id)
	if err != nil {
		return Playlist{}, nil, err
	}
	if items, err = change(items); err != nil {
		return Playlist{}, nil, err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM playlist_items WHERE playlist_id = ?`, id); err != nil {
		return Playlist{}, nil, err
	}
	if err := writeItems(ctx, tx, id, items); err != nil {
		return Playlist{}, nil, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE playlists SET updated_at_ms = max(updated_at_ms, ?) WHERE id = ?`, now.UnixMilli(), id); err != nil {
		return Playlist{}, nil, err
	}
	p, items, err := read(ctx, tx, profileID, id)
	if err != nil {
		return Playlist{}, nil, err
	}
	return p, items, tx.Commit()
}

func writeItems(ctx context.Context, tx *sql.Tx, playlistID string, items []Item) error {
	insert, err := tx.PrepareContext(ctx, `INSERT INTO playlist_items (id, playlist_id, position, track_id, added_at_ms)
		VALUES (?, ?, ?, ?, ?)`)
	if err != nil {
		return err
	}
	defer func() { _ = insert.Close() }()
	for i, it := range items {
		if _, err := insert.ExecContext(ctx, it.ID, playlistID, i, it.TrackID, it.AddedAt.UnixMilli()); err != nil {
			return err
		}
	}
	return nil
}

func read(ctx context.Context, tx *sql.Tx, profileID, id string) (Playlist, []Item, error) {
	p, err := scanPlaylist(tx.QueryRowContext(ctx, `SELECT `+playlistColumns+` FROM playlists
		WHERE id = ? AND profile_id = ?`, id, profileID))
	if errors.Is(err, sql.ErrNoRows) {
		return Playlist{}, nil, ErrNotFound
	}
	if err != nil {
		return Playlist{}, nil, err
	}
	rows, err := tx.QueryContext(ctx, `SELECT id, track_id, added_at_ms FROM playlist_items
		WHERE playlist_id = ? ORDER BY position`, id)
	if err != nil {
		return Playlist{}, nil, err
	}
	defer func() { _ = rows.Close() }()
	items := []Item{}
	for rows.Next() {
		var it Item
		var added int64
		if err := rows.Scan(&it.ID, &it.TrackID, &added); err != nil {
			return Playlist{}, nil, err
		}
		it.AddedAt = time.UnixMilli(added).UTC()
		items = append(items, it)
	}
	return p, items, rows.Err()
}

func scanPlaylist(row interface{ Scan(...any) error }) (Playlist, error) {
	var p Playlist
	var created, updated int64
	if err := row.Scan(&p.ID, &p.Name, &p.ItemCount, &created, &updated); err != nil {
		return Playlist{}, err
	}
	p.CreatedAt = time.UnixMilli(created).UTC()
	p.UpdatedAt = time.UnixMilli(updated).UTC()
	return p, nil
}
