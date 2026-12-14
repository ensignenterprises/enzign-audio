package favorites

import (
	"context"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct{ db *db.DB }

func (s store) list(ctx context.Context, profileID string) ([]Favorite, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT kind, item_id, created_at_ms FROM favorites
		WHERE profile_id = ? ORDER BY created_at_ms DESC, kind, item_id`, profileID)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	list := []Favorite{}
	for rows.Next() {
		var f Favorite
		var created int64
		if err := rows.Scan(&f.Kind, &f.ItemID, &created); err != nil {
			return nil, err
		}
		f.CreatedAt = time.UnixMilli(created).UTC()
		list = append(list, f)
	}
	return list, rows.Err()
}

func (s store) add(ctx context.Context, profileID string, kind Kind, itemID string, at time.Time) error {
	_, err := s.db.ExecContext(ctx, `INSERT INTO favorites (profile_id, kind, item_id, created_at_ms)
		VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING`, profileID, kind, itemID, at.UnixMilli())
	return err
}

func (s store) remove(ctx context.Context, profileID string, kind Kind, itemID string) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM favorites WHERE profile_id = ? AND kind = ? AND item_id = ?`,
		profileID, kind, itemID)
	return err
}
