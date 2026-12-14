package localaudio

import (
	"context"
	"database/sql"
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
