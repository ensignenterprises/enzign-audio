package library

import (
	"cmp"
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"path/filepath"
	"strings"

	"golang.org/x/text/unicode/norm"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/library/browse"
	"github.com/ensignenterprises/enzign-audio/server/internal/library/placement"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type store struct{ db *db.DB }

func (s store) browse() browse.Store { return browse.Store{DB: s.db} }

func (s store) nextGeneration(ctx context.Context) (generation int64, err error) {
	err = s.db.QueryRowContext(ctx, `UPDATE library_scan_generation SET generation = generation + 1 RETURNING generation`).Scan(&generation)
	return
}

func (s store) trackCount(ctx context.Context, rootID string) (count int, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT count(*) FROM library_tracks WHERE root_id = ?`, rootID).Scan(&count)
	return
}

func (s store) totalTracks(ctx context.Context) (count int, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT count(*) FROM library_tracks`).Scan(&count)
	return
}

func (s store) batchFiles(ctx context.Context, rootID string, batch []candidate) (map[string]catalogFile, error) {
	args := make([]any, 1, len(batch)+1)
	args[0] = rootID
	for _, entry := range batch {
		args = append(args, entry.path)
	}
	paths := strings.Repeat("?,", len(batch)-1) + "?"
	files, err := db.QueryRows(ctx, s.db, func(row db.Scanner) (f catalogFile, err error) {
		err = row.Scan(&f.path, &f.id, &f.size, &f.mtime, &f.ctime, &f.invalid, &f.identity, &f.reprobe, &f.gainDB, &f.music)
		return f, err
	}, `SELECT relative_path, id, size_bytes, mtime_ns, ctime_ns, invalid_media, file_identity, needs_reprobe, json_extract(normalized_tags, '$.GainDB'), album_id IS NOT NULL FROM library_tracks
		WHERE root_id = ? AND relative_path IN (`+paths+`)`, args...)
	if err != nil {
		return nil, err
	}
	prior := make(map[string]catalogFile, len(files))
	for _, file := range files {
		prior[file.path] = file
	}
	return prior, nil
}

func (s store) applyBatch(ctx context.Context, r root, generation int64, changes []fileChange) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	for _, change := range changes {
		if change.seenID != "" {
			if _, err := tx.ExecContext(ctx, `UPDATE library_tracks SET scan_generation = ?, invalid_media = ? WHERE id = ?`,
				generation, change.invalid, change.seenID); err != nil {
				return err
			}
		} else if err := putFile(ctx, tx, r, generation, change.file); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func (s store) pruneRoot(ctx context.Context, rootID string, generation int64) (int, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer func() { _ = tx.Rollback() }()
	res, err := tx.ExecContext(ctx, `DELETE FROM library_tracks WHERE root_id = ? AND (scan_generation < ? OR invalid_media = 1)`, rootID, generation)
	if err != nil {
		return 0, err
	}
	count, err := res.RowsAffected()
	if err != nil {
		return 0, err
	}
	if err := pruneGroups(ctx, tx); err != nil {
		return 0, err
	}
	return int(count), tx.Commit()
}

// fileGroup is the album or book a file belongs to, as stored with it.
type fileGroup struct {
	title, artist                            *string
	artistID, albumArtistID, albumID, bookID *string
}

// putGroup finds or creates the album or book for a file, on the shelf it was
// moved to or else on its folder's.
func putGroup(ctx context.Context, tx *sql.Tx, r root, f indexedFile) (g fileGroup, err error) {
	moved, err := placement.Get(ctx, tx, r.id, f.path)
	if err != nil {
		return g, err
	}
	kind, group := f.shelf(r, moved)
	id := rand.Text()
	if moved.Kind != "" {
		// A file that is moved away, back and away again finds its old group.
		id = group.id(r)
	}
	g.title, g.artist = new(norm.NFC.String(group.title)), optional(norm.NFC.String(group.artist))
	if kind == config.Spoken {
		err = tx.QueryRowContext(ctx, `INSERT INTO library_books (id, root_id, group_key) VALUES (?, ?, ?)
			ON CONFLICT (root_id, group_key) DO UPDATE SET group_key = excluded.group_key RETURNING id`,
			id, r.id, group.key).Scan(&g.bookID)
		return g, err
	}
	if g.artistID, err = putArtist(ctx, tx, f.Tags.Artist); err != nil {
		return g, err
	}
	if g.albumArtistID, err = putArtist(ctx, tx, group.artist); err != nil {
		return g, err
	}
	err = tx.QueryRowContext(ctx, `INSERT INTO library_albums (id, group_key) VALUES (?, ?)
		ON CONFLICT (group_key) DO UPDATE SET group_key = excluded.group_key RETURNING id`,
		id, group.key).Scan(&g.albumID)
	return g, err
}

// move puts a track, album or book on a shelf and returns the album or book
// that holds its first file afterwards.
func (s store) move(ctx context.Context, item apigen.MoveLibraryItemParamsKind, id string, kind config.LibraryKind) (group string, err error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback() }()
	files, err := placement.Files(ctx, tx, item, id)
	if err != nil {
		return "", err
	}
	if len(files) == 0 || files[0].Invalid {
		return "", errNotFound
	}
	if (files[0].BookID != "") == (kind == config.Spoken) {
		return files[0].Group(), nil
	}
	story := ""
	if item == apigen.MoveLibraryItemParamsKindAlbum {
		story = "moved:" + id
	}
	for i, f := range files {
		if err := placement.Set(ctx, tx, f, kind, story); err != nil {
			return "", err
		}
		file := indexedFile{path: f.Path}
		if err := json.Unmarshal([]byte(f.Tags), &file.Tags); err != nil {
			return "", err
		}
		g, err := putGroup(ctx, tx, root{id: f.RootID, LibraryRoot: f.Root}, file)
		if err != nil {
			return "", err
		}
		// A song that was never measured gets its loudness with the next scan.
		if _, err := tx.ExecContext(ctx, `UPDATE library_tracks SET collection = ?, collection_artist = ?,
			artist_id = ?, album_artist_id = ?, album_id = ?, book_id = ?,
			needs_reprobe = needs_reprobe OR (? AND json_extract(normalized_tags, '$.GainDB') IS NULL) WHERE id = ?`,
			g.title, g.artist, g.artistID, g.albumArtistID, g.albumID, g.bookID, kind == config.Music, f.ID); err != nil {
			return "", err
		}
		if i == 0 {
			group = *cmp.Or(g.albumID, g.bookID)
		}
	}
	if err := pruneGroups(ctx, tx); err != nil {
		return "", err
	}
	return group, tx.Commit()
}

func putFile(ctx context.Context, tx *sql.Tx, r root, generation int64, f indexedFile) error {
	group, err := putGroup(ctx, tx, r, f)
	if err != nil {
		return err
	}
	tags, err := json.Marshal(f.Tags)
	if err != nil {
		return err
	}
	raw, err := json.Marshal(f.RawTags)
	if err != nil {
		return err
	}
	chapters, err := json.Marshal(f.Chapters)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO library_tracks (
		id, root_id, relative_path, size_bytes, mtime_ns, ctime_ns, scan_generation,
		title, artist, collection, collection_artist, artist_id, album_artist_id, album_id, book_id,
		disc_number, track_number, duration_ms, codec, has_cover, normalized_tags, raw_tags, chapters, container, file_identity, audio_stream
	) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
	ON CONFLICT (root_id, relative_path) DO UPDATE SET
		size_bytes = excluded.size_bytes, mtime_ns = excluded.mtime_ns, ctime_ns = excluded.ctime_ns,
		scan_generation = excluded.scan_generation, invalid_media = 0, needs_reprobe = 0, title = excluded.title, artist = excluded.artist,
		collection = excluded.collection, collection_artist = excluded.collection_artist, artist_id = excluded.artist_id,
		album_artist_id = excluded.album_artist_id, album_id = excluded.album_id, book_id = excluded.book_id, disc_number = excluded.disc_number,
		track_number = excluded.track_number, duration_ms = excluded.duration_ms, codec = excluded.codec,
		has_cover = excluded.has_cover, normalized_tags = excluded.normalized_tags, raw_tags = excluded.raw_tags, chapters = excluded.chapters,
		container = excluded.container, file_identity = excluded.file_identity, audio_stream = excluded.audio_stream`,
		rand.Text(), r.id, f.path, f.size, f.mtime, f.ctime, generation,
		norm.NFC.String(f.title()), optional(norm.NFC.String(f.Tags.Artist)), group.title, group.artist,
		group.artistID, group.albumArtistID, group.albumID, group.bookID, optional(f.Tags.Disc), optional(f.Tags.Track), max(0, f.Duration.Milliseconds()), f.Codec,
		f.HasCover, string(tags), string(raw), string(chapters), f.Container, f.identity, f.AudioStream)
	return err
}

func putArtist(ctx context.Context, tx *sql.Tx, name string) (id *string, err error) {
	if name != "" {
		err = tx.QueryRowContext(ctx, `INSERT INTO library_artists (id, name_key, name) VALUES (?, ?, ?)
			ON CONFLICT (name_key) DO UPDATE SET name_key = excluded.name_key RETURNING id`,
			rand.Text(), strings.ToLower(name), name).Scan(&id)
	}
	return id, err
}

type catalogWriter interface {
	ExecContext(context.Context, string, ...any) (sql.Result, error)
}

func pruneGroups(ctx context.Context, tx catalogWriter) error {
	for _, query := range []string{
		`DELETE FROM library_albums WHERE NOT EXISTS (SELECT 1 FROM library_tracks WHERE album_id = library_albums.id)
		 AND NOT EXISTS (SELECT 1 FROM library_placements WHERE home = library_albums.id)`,
		`DELETE FROM library_books WHERE NOT EXISTS (SELECT 1 FROM library_tracks WHERE book_id = library_books.id)
		 AND NOT EXISTS (SELECT 1 FROM library_placements WHERE home = library_books.id)`,
		`DELETE FROM library_artists WHERE NOT EXISTS (SELECT 1 FROM library_tracks WHERE artist_id = library_artists.id)
		 AND NOT EXISTS (SELECT 1 FROM library_tracks WHERE album_artist_id = library_artists.id)`,
	} {
		if _, err := tx.ExecContext(ctx, query); err != nil {
			return err
		}
	}
	return nil
}

func (s store) playbackTrack(ctx context.Context, id string) (track playbackTrack, err error) {
	err = s.db.QueryRowContext(ctx, `SELECT r.path, t.relative_path, t.codec, t.container,
		t.size_bytes, t.mtime_ns, t.ctime_ns, t.file_identity, t.audio_stream, t.duration_ms,
		COALESCE(json_extract(t.raw_tags, '$.major_brand[0]'), '')
		FROM library_tracks t JOIN library_roots r ON r.id = t.root_id
		WHERE t.id = ? AND t.invalid_media = 0`, id).Scan(&track.root, &track.path,
		&track.codec, &track.container, &track.size, &track.mtime, &track.ctime, &track.identity, &track.audioStream, &track.durationMs, &track.brand)
	if errors.Is(err, sql.ErrNoRows) {
		return playbackTrack{}, ErrPlaybackNotFound
	}
	return track, err
}

func (s store) trackFiles(ctx context.Context) ([]TrackFile, error) {
	return db.QueryRows(ctx, s.db, func(row db.Scanner) (f TrackFile, err error) {
		var root, rel string
		err = row.Scan(&f.ID, &root, &rel, &f.AlbumID, &f.BookID, &f.Size, &f.DurationMS, &f.Title, &f.Artist, &f.Collection)
		f.Path = filepath.Join(root, filepath.FromSlash(rel))
		return f, err
	}, `SELECT t.id, r.path, t.relative_path, coalesce(t.album_id, ''), coalesce(t.book_id, ''),
		t.size_bytes, t.duration_ms, t.title, coalesce(t.artist, ''), t.collection
		FROM library_tracks t JOIN library_roots r ON r.id = t.root_id
		WHERE t.invalid_media = 0 ORDER BY r.path, t.relative_path`)
}

func (s store) filesOfSize(ctx context.Context, rootID string, size int64) ([]string, error) {
	return db.QueryRows(ctx, s.db, func(row db.Scanner) (p string, err error) {
		err = row.Scan(&p)
		return p, err
	}, `SELECT relative_path FROM library_tracks
		WHERE root_id = ? AND size_bytes = ? AND invalid_media = 0 ORDER BY relative_path`, rootID, size)
}

func (s store) duplicateFiles(ctx context.Context, p page) ([]apigen.DuplicateCandidate, error) {
	return db.QueryRows(ctx, s.db, func(row db.Scanner) (item apigen.DuplicateCandidate, err error) {
		var root, relative string
		err = row.Scan(&item.TrackId, &root, &relative, &item.SizeBytes, &item.DurationMs)
		item.Path = filepath.Join(root, filepath.FromSlash(relative))
		return item, err
	}, `WITH candidates AS (
 SELECT id, root_id, relative_path, size_bytes, duration_ms,
 count(*) OVER (PARTITION BY size_bytes, duration_ms) AS copies
 FROM library_tracks WHERE invalid_media = 0 AND size_bytes > 0
 )
 SELECT t.id, r.path, t.relative_path, t.size_bytes, t.duration_ms
 FROM candidates t JOIN library_roots r ON r.id = t.root_id
 WHERE t.copies > 1 ORDER BY t.size_bytes DESC, t.duration_ms, t.id LIMIT ? OFFSET ?`, p.limit+1, p.offset)
}

// configure makes the start-up roots managed, drops managed roots that are no
// longer configured and keeps roots added from an app. A start-up root takes
// over an app-added row for the same path; a different kind replaces it, and
// an app-added root inside or around a start-up root is dropped.
// It returns managed roots in configured order, then app-added roots.
func (s store) configure(ctx context.Context, roots []config.LibraryRoot) ([]root, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback() }()
	existing, err := listRoots(ctx, tx)
	if err != nil {
		return nil, err
	}
	active := make([]root, 0, len(roots)+len(existing))
	keep := make(map[string]bool, len(roots))
	removed := false
	for _, cfg := range roots {
		r := root{LibraryRoot: cfg, managed: true}
		err := tx.QueryRowContext(ctx, `INSERT INTO library_roots (id, path, kind, source) VALUES (?, ?, ?, ?)
			ON CONFLICT (path, kind) DO UPDATE SET source = excluded.source RETURNING id`,
			rand.Text(), cfg.Path, cfg.Kind, sourceConfig).Scan(&r.id)
		if err != nil {
			return nil, err
		}
		keep[r.id] = true
		active = append(active, r)
	}
	for _, old := range existing {
		switch {
		case keep[old.id]:
		case old.managed || overlapsConfigured(roots, old.Path):
			if err := deleteRoot(ctx, tx, old.id); err != nil {
				return nil, err
			}
			removed = true
		default:
			active = append(active, old)
		}
	}
	if removed {
		if err := pruneGroups(ctx, tx); err != nil {
			return nil, err
		}
	}
	return active, tx.Commit()
}

func listRoots(ctx context.Context, tx *sql.Tx) ([]root, error) {
	return db.QueryRows(ctx, tx, func(row db.Scanner) (r root, err error) {
		var source string
		err = row.Scan(&r.id, &r.Path, &r.Kind, &source)
		r.managed = source == sourceConfig
		return r, err
	}, `SELECT id, path, kind, source FROM library_roots ORDER BY rowid`)
}

func deleteRoot(ctx context.Context, tx *sql.Tx, id string) error {
	_, err := tx.ExecContext(ctx, `DELETE FROM library_roots WHERE id = ?`, id)
	return err
}

// relocate points each start-up root at its kind's current folder.
func (s store) relocate(ctx context.Context, roots []config.LibraryRoot) error {
	for _, r := range roots {
		if _, err := s.db.ExecContext(ctx, `UPDATE library_roots SET path = ? WHERE kind = ? AND source = ? AND path <> ?`,
			r.Path, r.Kind, sourceConfig, r.Path); err != nil {
			return err
		}
	}
	return nil
}

// deleteTrack drops a track whose file is gone, and any group it leaves empty.
func (s store) deleteTrack(ctx context.Context, id string) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	for _, query := range []string{
		// The same file added again starts on its folder's shelf.
		`DELETE FROM library_placements WHERE (root_id, relative_path) IN (SELECT root_id, relative_path FROM library_tracks WHERE id = ?)`,
		`DELETE FROM library_tracks WHERE id = ?`,
	} {
		if _, err := tx.ExecContext(ctx, query, id); err != nil {
			return err
		}
	}
	if err := pruneGroups(ctx, tx); err != nil {
		return err
	}
	return tx.Commit()
}

// addRoot stores an app-added root.
func (s store) addRoot(ctx context.Context, cfg config.LibraryRoot) (root, error) {
	r := root{LibraryRoot: cfg, id: rand.Text()}
	_, err := s.db.ExecContext(ctx, `INSERT INTO library_roots (id, path, kind, source) VALUES (?, ?, ?, ?)`,
		r.id, cfg.Path, cfg.Kind, sourceOwner)
	return r, err
}

// removeRoot deletes an app-added root with its catalog entries.
func (s store) removeRoot(ctx context.Context, id string) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	res, err := tx.ExecContext(ctx, `DELETE FROM library_roots WHERE id = ? AND source = ?`, id, sourceOwner)
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil {
		return err
	} else if n == 0 {
		return errNotFound
	}
	if err := pruneGroups(ctx, tx); err != nil {
		return err
	}
	return tx.Commit()
}
