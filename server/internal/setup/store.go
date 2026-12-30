package setup

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// settingsKey holds the settings as JSON. An older server ignores it.
const settingsKey = "settings"

type store struct{ db *db.DB }

// saved holds only what someone chose, so the rest follows the defaults of
// whichever version runs.
type saved struct {
	AwayFromHome  *bool         `json:"awayFromHome,omitempty"`
	Relay         *config.Relay `json:"relay,omitempty"`
	MemberUploads *bool         `json:"memberUploads,omitempty"`
	EbookFolder   *string       `json:"ebookFolder,omitempty"`
	KeepAwake     *bool         `json:"keepAwake,omitempty"`
	Finished      *bool         `json:"finished,omitempty"`
}

func (s store) load(ctx context.Context) (saved, error) {
	var raw string
	err := s.db.QueryRowContext(ctx, `SELECT value FROM server_meta WHERE key = ?`, settingsKey).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		return saved{}, nil
	}
	var out saved
	if err == nil {
		err = json.Unmarshal([]byte(raw), &out)
	}
	if err != nil {
		return saved{}, fmt.Errorf("read the server settings: %w", err)
	}
	return out, nil
}

func (s store) save(ctx context.Context, settings saved) error {
	raw, err := json.Marshal(settings)
	if err != nil {
		return err
	}
	_, err = s.db.ExecContext(ctx, `INSERT INTO server_meta (key, value) VALUES (?, ?)
		ON CONFLICT (key) DO UPDATE SET value = excluded.value`, settingsKey, string(raw))
	return err
}
