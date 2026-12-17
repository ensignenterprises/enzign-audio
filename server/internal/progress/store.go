package progress

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct{ db *db.DB }

const progressColumns = `kind, item_id, track_id, position_ms, duration_ms, playback_rate,
	finished_at_ms, hidden, updated_at_ms`

// save keeps the newer of the stored and the saved state. Ties go to the save.
func (s store) save(ctx context.Context, profileID string, kind Kind, itemID string, u Update) (Progress, error) {
	var finished any
	if u.Finished {
		finished = u.UpdatedAt.UnixMilli()
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return Progress{}, err
	}
	defer func() { _ = tx.Rollback() }()
	if _, err := tx.ExecContext(ctx, `INSERT INTO progress (profile_id, `+progressColumns+`)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT (profile_id, kind, item_id) DO UPDATE SET
			track_id = excluded.track_id, position_ms = excluded.position_ms,
			duration_ms = excluded.duration_ms, playback_rate = excluded.playback_rate,
			finished_at_ms = excluded.finished_at_ms, hidden = excluded.hidden,
			updated_at_ms = excluded.updated_at_ms
		WHERE excluded.updated_at_ms >= progress.updated_at_ms`,
		profileID, kind, itemID, u.TrackID, u.PositionMs, u.DurationMs, u.Rate, finished, u.Hidden,
		u.UpdatedAt.UnixMilli()); err != nil {
		return Progress{}, err
	}
	p, err := scanProgress(tx.QueryRowContext(ctx, `SELECT `+progressColumns+` FROM progress
		WHERE profile_id = ? AND kind = ? AND item_id = ?`, profileID, kind, itemID))
	if err != nil {
		return Progress{}, err
	}
	return p, tx.Commit()
}

func (s store) get(ctx context.Context, profileID string, kind Kind, itemID string) (Progress, error) {
	p, err := scanProgress(s.db.QueryRowContext(ctx, `SELECT `+progressColumns+` FROM progress
		WHERE profile_id = ? AND kind = ? AND item_id = ?`, profileID, kind, itemID))
	if errors.Is(err, sql.ErrNoRows) {
		return Progress{}, ErrNotFound
	}
	return p, err
}

func (s store) delete(ctx context.Context, profileID string, kind Kind, itemID string) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM progress WHERE profile_id = ? AND kind = ? AND item_id = ?`,
		profileID, kind, itemID)
	return err
}

func (s store) list(ctx context.Context, profileID string, unfinished bool, limit int) ([]Progress, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT `+progressColumns+` FROM progress
		WHERE profile_id = ? AND (NOT ? OR (finished_at_ms IS NULL AND hidden = 0))
		ORDER BY updated_at_ms DESC, kind, item_id LIMIT ?`, profileID, unfinished, limit)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	list := []Progress{}
	for rows.Next() {
		p, err := scanProgress(rows)
		if err != nil {
			return nil, err
		}
		list = append(list, p)
	}
	return list, rows.Err()
}

func (s store) markPlayed(ctx context.Context, profileID string, kind Kind, itemID string, at time.Time) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if _, err := tx.ExecContext(ctx, `INSERT INTO recents (profile_id, kind, item_id, played_at_ms) VALUES (?, ?, ?, ?)
		ON CONFLICT (profile_id, kind, item_id) DO UPDATE SET played_at_ms = max(played_at_ms, excluded.played_at_ms)`,
		profileID, kind, itemID, at.UnixMilli()); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM recents WHERE profile_id = ?1 AND (kind, item_id) NOT IN
		(SELECT kind, item_id FROM recents WHERE profile_id = ?1 ORDER BY played_at_ms DESC, kind, item_id LIMIT ?2)`,
		profileID, MaxRecents); err != nil {
		return err
	}
	return tx.Commit()
}

func (s store) recents(ctx context.Context, profileID string, limit int) ([]Recent, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT kind, item_id, played_at_ms FROM recents WHERE profile_id = ?
		ORDER BY played_at_ms DESC, kind, item_id LIMIT ?`, profileID, limit)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	list := []Recent{}
	for rows.Next() {
		var r Recent
		var played int64
		if err := rows.Scan(&r.Kind, &r.ItemID, &played); err != nil {
			return nil, err
		}
		r.PlayedAt = time.UnixMilli(played).UTC()
		list = append(list, r)
	}
	return list, rows.Err()
}

func scanProgress(row interface{ Scan(...any) error }) (Progress, error) {
	var p Progress
	var finished sql.NullInt64
	var updated int64
	if err := row.Scan(&p.Kind, &p.ItemID, &p.TrackID, &p.PositionMs, &p.DurationMs, &p.Rate,
		&finished, &p.Hidden, &updated); err != nil {
		return Progress{}, err
	}
	if finished.Valid {
		at := time.UnixMilli(finished.Int64).UTC()
		p.FinishedAt = &at
	}
	p.UpdatedAt = time.UnixMilli(updated).UTC()
	return p, nil
}

func (s store) saveQueue(ctx context.Context, profile string, q apigen.QueueSnapshot) error {
	data, err := json.Marshal(q)
	if err != nil {
		return err
	}
	_, err = s.db.ExecContext(ctx, `INSERT INTO playback_queue (profile_id, snapshot) VALUES (?, ?)
        ON CONFLICT(profile_id) DO UPDATE SET snapshot = excluded.snapshot`, profile, string(data))
	return err
}

func (s store) queue(ctx context.Context, profile string) (apigen.QueueSnapshot, error) {
	var q apigen.QueueSnapshot
	var data string
	err := s.db.QueryRowContext(ctx, `SELECT snapshot FROM playback_queue WHERE profile_id = ?`, profile).Scan(&data)
	if errors.Is(err, sql.ErrNoRows) {
		return q, errNoQueue
	}
	if err != nil {
		return q, err
	}
	err = json.Unmarshal([]byte(data), &q)
	return q, err
}

func (s store) putBookmark(ctx context.Context, profile, book, id string, p apigen.SpokenPosition, at time.Time) error {
	_, err := s.db.ExecContext(ctx, `INSERT INTO spoken_bookmarks
		(profile_id, book_id, id, track_id, position_ms, label, note, updated_at_ms)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT(profile_id, book_id, id) DO UPDATE SET
		track_id=excluded.track_id, position_ms=excluded.position_ms, label=excluded.label,
		note=excluded.note, updated_at_ms=excluded.updated_at_ms, imported=0`,
		profile, book, id, p.TrackId, p.PositionMs, p.Label, p.Note, at.UnixMilli())
	return err
}

func (s store) bookmarks(ctx context.Context, profile, book string) ([]apigen.SpokenBookmark, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT id, track_id, position_ms, label, note
		FROM spoken_bookmarks WHERE profile_id=?1 AND book_id=coalesce((SELECT book_id FROM library_book_aliases WHERE id=?2), ?2) ORDER BY updated_at_ms DESC, id`, profile, book)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	list := []apigen.SpokenBookmark{}
	for rows.Next() {
		var b apigen.SpokenBookmark
		p := &b.Position
		if err := rows.Scan(&b.Id, &p.TrackId, &p.PositionMs, &p.Label, &p.Note); err != nil {
			return nil, err
		}
		list = append(list, b)
	}
	return list, rows.Err()
}

func (s store) deleteBookmark(ctx context.Context, profile, book, id string) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM spoken_bookmarks WHERE profile_id=?1 AND book_id=coalesce((SELECT book_id FROM library_book_aliases WHERE id=?2), ?2) AND id=?3`, profile, book, id)
	return err
}
