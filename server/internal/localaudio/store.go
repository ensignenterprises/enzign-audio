package localaudio

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Source is a read-only snapshot of a Local Audio database.
type Source struct {
	db *sql.DB
}

func (s *Source) schemaVersion(ctx context.Context) (version int64, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT max(version_id) FROM goose_db_version WHERE is_applied = 1`).Scan(&version)
	return version, err
}

// read loads everything the planner needs. Local Audio households are small
// enough to hold in memory.
func (s *Source) read(ctx context.Context) (*snapshot, error) {
	snap := &snapshot{
		RecordingAssets:   map[string][]string{},
		AssetRecording:    map[string]string{},
		RecordingTags:     map[string]tags{},
		ReleaseRecordings: map[string][]string{},
		EditionParts:      map[string][]part{},
		Titles:            map[item]string{},
	}
	playlistIndex := map[string]int{}
	steps := []struct {
		query string
		scan  func(*sql.Rows) error
	}{
		{`SELECT id, username, role, theme, created_at_ms FROM app_user
			WHERE role IN ('admin', 'listener') ORDER BY created_at_ms, username`, func(r *sql.Rows) error {
			var a Account
			var role string
			err := r.Scan(&a.ID, &a.Name, &role, &a.Theme, &a.CreatedAtMS)
			a.Admin = role == "admin"
			snap.Accounts = append(snap.Accounts, a)
			return err
		}},
		{`SELECT id, name, path, kind FROM library_root ORDER BY path`, func(r *sql.Rows) error {
			var x root
			err := r.Scan(&x.ID, &x.Name, &x.Path, &x.Kind)
			snap.Roots = append(snap.Roots, x)
			return err
		}},
		{`SELECT a.id, a.root_id, a.rel_path, a.size_bytes, coalesce(a.duration_ms, 0), coalesce(a.media_kind, ''),
			coalesce((SELECT h.digest FROM asset_hash h WHERE h.asset_id = a.id AND h.kind = 'file_sha256_v1'
				ORDER BY h.schema_version DESC LIMIT 1), '')
			FROM asset a ORDER BY a.root_id, a.rel_path`, func(r *sql.Rows) error {
			var x asset
			err := r.Scan(&x.ID, &x.RootID, &x.RelPath, &x.Size, &x.DurationMS, &x.MediaKind, &x.SHA256)
			snap.Assets = append(snap.Assets, x)
			return err
		}},
		{`SELECT recording_id, asset_id FROM recording_asset
			ORDER BY recording_id, preferred DESC, coalesce(confidence, 0) DESC, asset_id`, func(r *sql.Rows) error {
			var rec, a string
			err := r.Scan(&rec, &a)
			snap.RecordingAssets[rec] = append(snap.RecordingAssets[rec], a)
			if _, ok := snap.AssetRecording[a]; !ok {
				snap.AssetRecording[a] = rec
			}
			return err
		}},
		{`SELECT r.id, r.title,
			coalesce((SELECT ar.name FROM recording_artist ra JOIN artist ar ON ar.id = ra.artist_id
				WHERE ra.recording_id = r.id ORDER BY ra.ordinal, ra.role LIMIT 1), ''),
			coalesce((SELECT g.title FROM release_track t JOIN release_group g ON g.id = t.release_id
				WHERE t.recording_id = r.id ORDER BY g.id LIMIT 1), ''),
			coalesce(r.duration_ms, 0)
			FROM recording r`, func(r *sql.Rows) error {
			var id string
			var t tags
			err := r.Scan(&id, &t.Title, &t.Artist, &t.Album, &t.DurationMS)
			snap.RecordingTags[id] = t
			return err
		}},
		{`SELECT release_id, recording_id FROM release_track ORDER BY release_id, ordinal`, func(r *sql.Rows) error {
			var rel, rec string
			err := r.Scan(&rel, &rec)
			snap.ReleaseRecordings[rel] = append(snap.ReleaseRecordings[rel], rec)
			return err
		}},
		{`SELECT edition_id, asset_id, global_start_ms, global_end_ms, asset_start_ms FROM edition_asset
			ORDER BY edition_id, ordinal`, func(r *sql.Rows) error {
			var ed string
			var p part
			err := r.Scan(&ed, &p.AssetID, &p.GlobalStartMS, &p.GlobalEndMS, &p.AssetStartMS)
			snap.EditionParts[ed] = append(snap.EditionParts[ed], p)
			return err
		}},
		{`SELECT 'release', id, title FROM release_group
			UNION ALL SELECT 'spoken_edition', e.id, coalesce(e.title_override, w.title)
			FROM spoken_edition e JOIN spoken_work w ON w.id = e.work_id`, func(r *sql.Rows) error {
			var it item
			var title string
			err := r.Scan(&it.Kind, &it.ID, &title)
			snap.Titles[it] = title
			return err
		}},
		{`SELECT user_id, media_kind, media_item_id, created_at_ms FROM favorite
			ORDER BY user_id, created_at_ms, media_item_id`, func(r *sql.Rows) error {
			var f srcFavorite
			err := r.Scan(&f.UserID, &f.Item.Kind, &f.Item.ID, &f.CreatedAtMS)
			snap.Favorites = append(snap.Favorites, f)
			return err
		}},
		{`SELECT id, user_id, name, created_at_ms, updated_at_ms FROM playlist
			ORDER BY user_id, created_at_ms, id`, func(r *sql.Rows) error {
			var p srcPlaylist
			err := r.Scan(&p.ID, &p.UserID, &p.Name, &p.CreatedAtMS, &p.UpdatedAtMS)
			playlistIndex[p.ID] = len(snap.Playlists)
			snap.Playlists = append(snap.Playlists, p)
			return err
		}},
		{`SELECT playlist_id, media_kind, media_item_id FROM playlist_item ORDER BY playlist_id, ordinal`, func(r *sql.Rows) error {
			var id string
			var it item
			if err := r.Scan(&id, &it.Kind, &it.ID); err != nil {
				return err
			}
			if i, ok := playlistIndex[id]; ok {
				snap.Playlists[i].Items = append(snap.Playlists[i].Items, it)
			}
			return nil
		}},
		{`SELECT user_id, media_kind, media_item_id, position_ms, duration_ms, state, playback_rate, hidden,
			updated_at_ms, coalesce(finished_at_ms, 0) FROM playback_progress
			ORDER BY user_id, updated_at_ms, media_item_id`, func(r *sql.Rows) error {
			var p srcProgress
			err := r.Scan(&p.UserID, &p.Item.Kind, &p.Item.ID, &p.PositionMS, &p.DurationMS, &p.State, &p.Rate,
				&p.Hidden, &p.UpdatedAtMS, &p.FinishedAtMS)
			snap.Progress = append(snap.Progress, p)
			return err
		}},
		{`SELECT user_id, media_kind, media_item_id, position_ms, coalesce(label, ''), coalesce(note, ''), created_at_ms
			FROM bookmark ORDER BY user_id, created_at_ms, id`, func(r *sql.Rows) error {
			var b srcBookmark
			err := r.Scan(&b.UserID, &b.Item.Kind, &b.Item.ID, &b.PositionMS, &b.Label, &b.Note, &b.CreatedAtMS)
			snap.Bookmarks = append(snap.Bookmarks, b)
			return err
		}},
		{`SELECT user_id, media_kind, media_item_id, played_at_ms FROM play_history
			ORDER BY user_id, played_at_ms, media_item_id`, func(r *sql.Rows) error {
			var p srcPlay
			err := r.Scan(&p.UserID, &p.Item.Kind, &p.Item.ID, &p.PlayedAtMS)
			snap.Plays = append(snap.Plays, p)
			return err
		}},
	}
	for _, step := range steps {
		if err := s.each(ctx, step.query, step.scan); err != nil {
			return nil, err
		}
	}
	return snap, nil
}

func (s *Source) each(ctx context.Context, query string, scan func(*sql.Rows) error) error {
	rows, err := s.db.QueryContext(ctx, query)
	if err != nil {
		return err
	}
	defer func() { _ = rows.Close() }()
	for rows.Next() {
		if err := scan(rows); err != nil {
			return err
		}
	}
	return rows.Err()
}

// sink writes an import into this server's tables. The favorites, playlists
// and progress migrations allow an importer to write rows directly with the
// original timestamps; profiles go through internal/profiles.
type sink struct{ tx *sql.Tx }

// importMarker records an import in server_meta, so a second run is
// refused, and the rows it inserted, so -replace deletes only those.
type importMarker struct {
	Rows []importedRows `json:"rows"`
}

// importedRows are the rows an import inserted for one profile. A row the
// profile already had is not listed, even if the import updated it.
type importedRows struct {
	ProfileID string        `json:"profile_id"`
	Bookmarks []bookmarkKey `json:"bookmarks,omitempty"`
	Favorites []rowKey      `json:"favorites,omitempty"`
	Playlists []string      `json:"playlists,omitempty"`
	Progress  []rowKey      `json:"progress,omitempty"`
	Recents   []rowKey      `json:"recents,omitempty"`
}

type bookmarkKey struct {
	Book string `json:"book"`
	ID   string `json:"id"`
}

type rowKey struct {
	Kind string `json:"kind"`
	ID   string `json:"id"`
}

const markerKey = "local_audio_import"

func (s sink) marker(ctx context.Context) (m importMarker, found bool, err error) {
	var value string
	err = s.tx.QueryRowContext(ctx, `SELECT value FROM server_meta WHERE key = ?`, markerKey).Scan(&value)
	if errors.Is(err, sql.ErrNoRows) {
		return m, false, nil
	}
	if err != nil {
		return m, false, err
	}
	return m, true, json.Unmarshal([]byte(value), &m)
}

func (s sink) setMarker(ctx context.Context, m importMarker) error {
	value, err := json.Marshal(m)
	if err != nil {
		return err
	}
	_, err = s.tx.ExecContext(ctx, `INSERT INTO server_meta (key, value) VALUES (?, ?)
		ON CONFLICT (key) DO UPDATE SET value = excluded.value`, markerKey, string(value))
	return err
}

// keyed matches (kind, item_id) against a JSON array of rowKey.
const keyed = ` AND (kind, item_id) IN (SELECT value ->> 'kind', value ->> 'id' FROM json_each(?))`

// clear deletes the rows an earlier import inserted.
func (s sink) clear(ctx context.Context, imported []importedRows) error {
	for _, r := range imported {
		for _, step := range []struct {
			stmt string
			keys any
		}{
			{`DELETE FROM spoken_bookmarks WHERE imported=1 AND profile_id = ? AND (book_id, id) IN
				(SELECT value ->> 'book', value ->> 'id' FROM json_each(?))`, r.Bookmarks},
			{`DELETE FROM favorites WHERE profile_id = ?` + keyed, r.Favorites},
			{`DELETE FROM playlists WHERE profile_id = ? AND id IN (SELECT value FROM json_each(?))`, r.Playlists},
			{`DELETE FROM progress WHERE profile_id = ?` + keyed, r.Progress},
			{`DELETE FROM recents WHERE profile_id = ?` + keyed, r.Recents},
		} {
			keys, err := json.Marshal(step.keys)
			if err != nil {
				return err
			}
			if _, err := s.tx.ExecContext(ctx, step.stmt, r.ProfileID, string(keys)); err != nil {
				return err
			}
		}
	}
	return nil
}

// exists runs a SELECT EXISTS query for one (profile, kind, item).
func (s sink) exists(ctx context.Context, query, profileID, kind, itemID string) (found bool, err error) {
	err = s.tx.QueryRowContext(ctx, query, profileID, kind, itemID).Scan(&found)
	return found, err
}

// favorite adds a favorite the profile doesn't have yet.
func (s sink) favorite(ctx context.Context, profileID, kind, itemID string, createdAtMS int64) (inserted bool, err error) {
	res, err := s.tx.ExecContext(ctx, `INSERT INTO favorites (profile_id, kind, item_id, created_at_ms) VALUES (?, ?, ?, ?)
		ON CONFLICT DO NOTHING`, profileID, kind, itemID, createdAtMS)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

func (s sink) playlist(ctx context.Context, profileID, name string, createdAtMS, updatedAtMS int64, tracks []string) (string, error) {
	id := rand.Text()
	if _, err := s.tx.ExecContext(ctx, `INSERT INTO playlists (id, profile_id, name, created_at_ms, updated_at_ms)
		VALUES (?, ?, ?, ?, ?)`, id, profileID, name, createdAtMS, max(createdAtMS, updatedAtMS)); err != nil {
		return "", err
	}
	insert, err := s.tx.PrepareContext(ctx, `INSERT INTO playlist_items (id, playlist_id, position, track_id, added_at_ms)
		VALUES (?, ?, ?, ?, ?)`)
	if err != nil {
		return "", err
	}
	defer func() { _ = insert.Close() }()
	for i, track := range tracks {
		if _, err := insert.ExecContext(ctx, rand.Text(), id, i, track, max(createdAtMS, updatedAtMS)); err != nil {
			return "", err
		}
	}
	return id, nil
}

type progressRow struct {
	kind, itemID, trackID    string
	positionMS               int64
	durationMS, finishedAtMS *int64 // nil is NULL
	rate                     float64
	hidden                   bool
	updatedAtMS              int64
}

// progress saves a position unless the profile has a newer one. inserted
// means the profile had none; applied means the import's position is kept.
func (s sink) progress(ctx context.Context, profileID string, r progressRow) (inserted, applied bool, err error) {
	existed, err := s.exists(ctx, `SELECT EXISTS (SELECT 1 FROM progress WHERE profile_id = ? AND kind = ? AND item_id = ?)`,
		profileID, r.kind, r.itemID)
	if err != nil {
		return false, false, err
	}
	res, err := s.tx.ExecContext(ctx, `INSERT INTO progress (profile_id, kind, item_id, track_id, position_ms,
		duration_ms, playback_rate, finished_at_ms, hidden, updated_at_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT DO UPDATE SET track_id = excluded.track_id, position_ms = excluded.position_ms,
			duration_ms = excluded.duration_ms, playback_rate = excluded.playback_rate,
			finished_at_ms = excluded.finished_at_ms, hidden = excluded.hidden, updated_at_ms = excluded.updated_at_ms
		WHERE excluded.updated_at_ms > progress.updated_at_ms`,
		profileID, r.kind, r.itemID, r.trackID, r.positionMS, r.durationMS, r.rate, r.finishedAtMS, r.hidden, r.updatedAtMS)
	if err != nil {
		return false, false, err
	}
	n, err := res.RowsAffected()
	return !existed, n == 1, err
}

// recent records a play. A recent the profile has keeps the later time; a
// new one is added only when mayInsert. kept means the profile now has it.
func (s sink) recent(ctx context.Context, profileID, kind, itemID string, playedAtMS int64, mayInsert bool) (inserted, kept bool, err error) {
	existed, err := s.exists(ctx, `SELECT EXISTS (SELECT 1 FROM recents WHERE profile_id = ? AND kind = ? AND item_id = ?)`,
		profileID, kind, itemID)
	if err != nil || (!existed && !mayInsert) {
		return false, false, err
	}
	_, err = s.tx.ExecContext(ctx, `INSERT INTO recents (profile_id, kind, item_id, played_at_ms) VALUES (?, ?, ?, ?)
		ON CONFLICT DO UPDATE SET played_at_ms = max(played_at_ms, excluded.played_at_ms)`, profileID, kind, itemID, playedAtMS)
	return !existed, err == nil, err
}

// recentRoom is how many recents a profile can gain before reaching limit.
func (s sink) recentRoom(ctx context.Context, profileID string, limit int) (int, error) {
	var n int
	err := s.tx.QueryRowContext(ctx, `SELECT count(*) FROM recents WHERE profile_id = ?`, profileID).Scan(&n)
	return max(0, limit-n), err
}

// Imported reports whether database already holds a Local Audio import.
func Imported(ctx context.Context, database *db.DB) (bool, error) {
	var found bool
	err := database.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM server_meta WHERE key = ?)`, markerKey).Scan(&found)
	return found, err
}

func (s sink) bookmark(ctx context.Context, profile string, b Bookmark) (bookmarkKey, error) {
	key := bookmarkKey{Book: b.Target.ID, ID: rand.Text()}
	_, err := s.tx.ExecContext(ctx, `INSERT INTO spoken_bookmarks
		(profile_id, book_id, id, track_id, position_ms, label, note, updated_at_ms, imported)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)`, profile, key.Book, key.ID, b.Target.TrackID,
		max(0, b.Target.OffsetMS), bookmarkText(b.Label, 160), bookmarkText(b.Note, 4096), b.CreatedAtMS)
	return key, err
}

// Only these fields can reach the archive. In particular, never copy credentials,
// jobs, absolute media paths, or arbitrary columns added by a source database.
func archiveQueries(version int64) map[string]string {
	const selected = " IN (SELECT value FROM json_each(?1))"
	const included = ` WHERE NOT EXISTS (SELECT 1 FROM voice v WHERE v.id=n.voice_id AND v.kind='custom'
		AND coalesce(v.owner_user_id,'')!='' AND v.owner_user_id NOT` + selected + ")"
	const narration = "CASE WHEN narration_id IN (SELECT n.id FROM narration n" + included + ") THEN narration_id END AS narration_id"
	progress := "SELECT user_id,book_id,revision_id,chapter,word," + narration + ",playback_rate,updated_at_ms"
	if version >= 22 {
		progress += ",silent"
	}
	queries := map[string]string{
		"book":               "SELECT id,title,author,source_format,source_sha256,status,current_revision_id,CASE WHEN created_by" + selected + " THEN created_by END AS created_by,created_at_ms,updated_at_ms FROM book",
		"book_revision":      "SELECT id,book_id,seq,content,sha256,word_count,created_at_ms FROM book_revision",
		"book_pronunciation": "SELECT id,word,word_key,ipa,exact,created_at_ms,updated_at_ms FROM book_pronunciation",
		"book_progress":      progress + " FROM book_progress WHERE user_id" + selected,
		"learn_attempt":      "SELECT user_id,id,result_json,practiced_at FROM learn_attempt WHERE user_id" + selected,
		"learn_settings":     "SELECT user_id,settings_json FROM learn_settings WHERE user_id" + selected,
		"voice": `SELECT id,name,engine,engine_key,engine_rev,lang,owner_user_id,consent_note,ref_transcript,package_sha256,hidden,created_at_ms,
			coalesce(package_path,'')!='' AS has_reference,coalesce(sample_path,'')!='' AS has_sample FROM voice WHERE kind='custom' AND (owner_user_id IS NULL OR owner_user_id=''
			OR owner_user_id` + selected + ")",
		"narration": "SELECT id,book_id,revision_id,kind,voice_id,edition_id,label,status,created_at_ms,updated_at_ms FROM narration n" + included,
		"narration_track": `SELECT n.book_id,t.narration_id,t.seq,t.chapter,t.asset_id,t.duration_ms,t.sync,t.qa,t.status,t.pron_hash,
			n.kind='tts' AND t.status='ready' AS has_audio FROM narration_track t JOIN narration n ON n.id=t.narration_id` + included,
	}
	if version >= 22 {
		queries["book_annotation"] = `SELECT id,user_id,revision_id,chapter,kind,start_word,start_offset,end_word,end_offset,
			excerpt,note,created_at_ms FROM book_annotation WHERE user_id` + selected
	}
	return queries
}

func (s *Source) exportRows(ctx context.Context, query, selected string) (*sql.Rows, error) {
	if strings.Contains(query, "?") {
		return s.db.QueryContext(ctx, query, selected)
	}
	return s.db.QueryContext(ctx, query)
}
