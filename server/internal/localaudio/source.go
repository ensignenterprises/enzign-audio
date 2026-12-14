// Package localaudio reads a Local Audio database and plans how its
// per-person data maps onto this server's library (ADR 0013). It never
// writes to the Local Audio database: it works on a private copy.
package localaudio

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// SchemaVersion is the newest Local Audio schema the importer understands.
// The importer reads tables up to this migration.
const SchemaVersion = 22

// minSchemaVersion is the first schema with every table the importer reads.
const minSchemaVersion = 19

// ErrSchema reports a Local Audio database the importer can't read.
var ErrSchema = errors.New("localaudio: unsupported Local Audio database")

// OpenSource copies the database at path (and its write-ahead log, if any)
// into workDir and opens the copy. Stop Local Audio first, so the copy is
// consistent; the copy is checked before use.
func OpenSource(ctx context.Context, path, workDir string) (*Source, error) {
	if err := os.MkdirAll(workDir, 0o700); err != nil {
		return nil, fmt.Errorf("create work directory: %w", err)
	}
	dst := filepath.Join(workDir, "local-audio.db")
	if err := copyFile(path, dst, true); err != nil {
		return nil, fmt.Errorf("copy Local Audio database: %w", err)
	}
	if err := copyFile(path+"-wal", dst+"-wal", false); err != nil {
		return nil, fmt.Errorf("copy Local Audio database log: %w", err)
	}
	pool, err := db.OpenForeign(ctx, dst)
	if errors.Is(err, db.ErrDamaged) {
		return nil, fmt.Errorf("%w: the copy is damaged; stop Local Audio and try again: %w", ErrSchema, err)
	}
	if err != nil {
		return nil, fmt.Errorf("%w: %w", ErrSchema, err)
	}
	src := &Source{db: pool}
	if err := src.check(ctx); err != nil {
		return nil, errors.Join(err, pool.Close())
	}
	return src, nil
}

// Close closes the snapshot. The copy stays in the work directory.
func (s *Source) Close() error { return s.db.Close() }

func (s *Source) check(ctx context.Context) error {
	version, err := s.schemaVersion(ctx)
	if err != nil {
		return fmt.Errorf("%w: no schema version: %w", ErrSchema, err)
	}
	if version < minSchemaVersion || version > SchemaVersion {
		return fmt.Errorf("%w: schema version %d, need %d to %d", ErrSchema, version, minSchemaVersion, SchemaVersion)
	}
	return nil
}

func copyFile(src, dst string, required bool) (retErr error) {
	in, err := os.Open(src) //nolint:gosec // the owner names Local Audio's database
	if errors.Is(err, os.ErrNotExist) && !required {
		if err := os.Remove(dst); err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
		return nil
	}
	if err != nil {
		return err
	}
	defer func() { _ = in.Close() }()
	out, err := os.OpenFile(dst, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0o600) //nolint:gosec // our own work directory
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, out.Close()) }()
	if _, err := io.Copy(out, in); err != nil {
		return err
	}
	return out.Sync()
}
