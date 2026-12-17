package ebooks

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func (s *Service) reading(ctx context.Context, profile, id string) (apigen.EbookReading, error) {
	var state apigen.EbookReading
	var raw string
	err := s.database.QueryRowContext(ctx, "SELECT state FROM ebook_reading WHERE profile_id=? AND ebook_id=?", profile, id).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		return apigen.EbookReading{Marks: []apigen.EbookMark{}}, nil
	}
	if err != nil {
		return state, err
	}
	err = json.Unmarshal([]byte(raw), &state)
	return state, err
}

// Compare and swap in a single statement so two readers cannot silently
// overwrite one another's highlights.
func (s *Service) writeReading(ctx context.Context, profile, id string, state apigen.EbookReading) (apigen.EbookReading, error) {
	state.Revision++
	raw, err := json.Marshal(state)
	if err != nil {
		return state, err
	}
	var result sql.Result
	if state.Revision == 1 {
		result, err = s.database.ExecContext(ctx, `INSERT INTO ebook_reading (profile_id, ebook_id, revision, state)
            VALUES (?, ?, 1, ?) ON CONFLICT (profile_id, ebook_id) DO NOTHING`, profile, id, string(raw))
	} else {
		result, err = s.database.ExecContext(ctx, `UPDATE ebook_reading SET revision=?, state=?
            WHERE profile_id=? AND ebook_id=? AND revision=?`, state.Revision, string(raw), profile, id, state.Revision-1)
	}
	if err != nil {
		return state, err
	}
	n, err := result.RowsAffected()
	if err == nil && n == 0 {
		return state, conflict
	}
	return state, err
}
