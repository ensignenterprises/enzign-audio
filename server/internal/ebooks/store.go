package ebooks

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// reading returns a profile's saved place. A file that was copied again has a
// new ID, so its place moves there from the ID the same filename had before.
func (s *Service) reading(ctx context.Context, profile, id, filename string) (apigen.EbookReading, error) {
	state, err := s.stored(ctx, profile, id)
	if !errors.Is(err, sql.ErrNoRows) {
		return state, err
	}
	if _, err := s.database.ExecContext(ctx, `UPDATE ebook_reading SET ebook_id=?1
		WHERE profile_id=?2 AND ebook_id=(SELECT ebook_id FROM ebook_reading
			WHERE profile_id=?2 AND filename=?3 ORDER BY revision DESC LIMIT 1)
		AND NOT EXISTS (SELECT 1 FROM ebook_reading WHERE profile_id=?2 AND ebook_id=?1)`, id, profile, filename); err != nil {
		return state, err
	}
	// Read again even if nothing moved: another request may have moved it.
	state, err = s.stored(ctx, profile, id)
	if errors.Is(err, sql.ErrNoRows) {
		return apigen.EbookReading{Marks: []apigen.EbookMark{}, Bookmarks: &[]apigen.EbookBookmark{}}, nil
	}
	return state, err
}

func (s *Service) stored(ctx context.Context, profile, id string) (apigen.EbookReading, error) {
	var state apigen.EbookReading
	var raw string
	if err := s.database.QueryRowContext(ctx, `SELECT state FROM ebook_reading
		WHERE profile_id=? AND ebook_id=?`, profile, id).Scan(&raw); err != nil {
		return state, err
	}
	err := json.Unmarshal([]byte(raw), &state)
	if state.Bookmarks == nil {
		state.Bookmarks = &[]apigen.EbookBookmark{}
	}
	return state, err
}

// nameReadings adds the filename to places saved before filenames were kept,
// for every profile. filenames maps the IDs on the shelf to their files.
func (s *Service) nameReadings(ctx context.Context, filenames map[string]string) error {
	unnamed, err := db.QueryRows(ctx, s.database, func(row db.Scanner) (id string, err error) {
		return id, row.Scan(&id)
	}, `SELECT DISTINCT ebook_id FROM ebook_reading WHERE filename IS NULL`)
	if err != nil {
		return err
	}
	for _, id := range unnamed {
		filename, ok := filenames[id]
		if !ok {
			continue
		}
		if _, err := s.database.ExecContext(ctx, `UPDATE ebook_reading SET filename=?
			WHERE ebook_id=? AND filename IS NULL`, filename, id); err != nil {
			return err
		}
	}
	return nil
}

// Compare and swap in a single statement so two readers cannot silently
// overwrite one another's highlights.
func (s *Service) writeReading(ctx context.Context, profile, id, filename string, state apigen.EbookReading) (apigen.EbookReading, error) {
	state.Revision++
	raw, err := json.Marshal(state)
	if err != nil {
		return state, err
	}
	var result sql.Result
	if state.Revision == 1 {
		result, err = s.database.ExecContext(ctx, `INSERT INTO ebook_reading (profile_id, ebook_id, revision, state, filename)
            VALUES (?, ?, 1, ?, ?) ON CONFLICT (profile_id, ebook_id) DO NOTHING`, profile, id, string(raw), filename)
	} else {
		result, err = s.database.ExecContext(ctx, `UPDATE ebook_reading SET revision=?, state=?, filename=?
            WHERE profile_id=? AND ebook_id=? AND revision=?`, state.Revision, string(raw), filename, profile, id, state.Revision-1)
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
