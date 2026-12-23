// Package placement remembers which files were moved between music and stories.
package placement

import (
	"context"
	"database/sql"
	"errors"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Placement is where a file was moved to. It is empty for a file that is
// still on the shelf of its library folder.
type Placement struct {
	Kind config.LibraryKind
	// Story is shared by the parts of one story, and empty for a single file.
	Story string
}

// Get returns the placement of a file.
func Get(ctx context.Context, tx *sql.Tx, rootID, path string) (p Placement, err error) {
	err = tx.QueryRowContext(ctx, `SELECT kind, story FROM library_placements WHERE root_id = ? AND relative_path = ?`,
		rootID, path).Scan(&p.Kind, &p.Story)
	if errors.Is(err, sql.ErrNoRows) {
		return Placement{}, nil
	}
	return p, err
}

// File is an indexed file with the album or book it is in now.
type File struct {
	ID, Path, Tags  string // Tags is JSON.
	RootID          string
	Root            config.LibraryRoot
	AlbumID, BookID string
	Invalid         bool
}

// Group is the file's album or book.
func (f File) Group() string { return f.AlbumID + f.BookID }

// Files lists the files of a track, album or book, playable ones first.
func Files(ctx context.Context, tx *sql.Tx, item apigen.MoveLibraryItemParamsKind, id string) ([]File, error) {
	column := map[apigen.MoveLibraryItemParamsKind]string{
		apigen.MoveLibraryItemParamsKindAlbum: "album_id",
		apigen.MoveLibraryItemParamsKindBook:  "book_id",
		apigen.MoveLibraryItemParamsKindTrack: "id",
	}[item]
	if column == "" {
		return nil, nil
	}
	return db.QueryRows(ctx, tx, func(row db.Scanner) (f File, err error) {
		err = row.Scan(&f.ID, &f.Path, &f.Tags, &f.RootID, &f.Root.Path, &f.Root.Kind, &f.AlbumID, &f.BookID, &f.Invalid)
		return f, err
	}, `SELECT t.id, t.relative_path, t.normalized_tags, r.id, r.path, r.kind,
		coalesce(t.album_id, ''), coalesce(t.book_id, ''), t.invalid_media
		FROM library_tracks t JOIN library_roots r ON r.id = t.root_id WHERE t.`+column+` = ?
		ORDER BY t.invalid_media, coalesce(t.disc_number, 1), t.track_number IS NULL, t.track_number,
		t.relative_path COLLATE NOCASE, t.id`, id)
}

// Set stores where a file is moved to, or forgets it if that is the shelf of
// its library folder.
func Set(ctx context.Context, tx *sql.Tx, f File, kind config.LibraryKind, story string) error {
	if kind == f.Root.Kind {
		_, err := tx.ExecContext(ctx, `DELETE FROM library_placements WHERE root_id = ? AND relative_path = ?`, f.RootID, f.Path)
		return err
	}
	_, err := tx.ExecContext(ctx, `INSERT INTO library_placements (root_id, relative_path, kind, story, home) VALUES (?, ?, ?, ?, ?)
		ON CONFLICT (root_id, relative_path) DO UPDATE SET kind = excluded.kind, story = excluded.story, home = excluded.home`,
		f.RootID, f.Path, kind, story, f.Group())
	return err
}
