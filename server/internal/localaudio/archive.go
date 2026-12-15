package localaudio

import (
	"archive/zip"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// ExportArchive preserves deferred features independently of the live import.
// It reads the same private snapshot as the planner. A completed archive remains
// useful even if the subsequent import fails.
func ExportArchive(ctx context.Context, work, data string, people []Person) error {
	pool, err := db.OpenForeign(ctx, filepath.Join(work, "local-audio.db"))
	if err != nil {
		return err
	}
	defer func() { _ = pool.Close() }()
	src := &Source{db: pool}
	version, err := src.schemaVersion(ctx)
	if err != nil || version < minSchemaVersion || version > SchemaVersion {
		return ErrSchema
	}
	root, err := os.OpenRoot(data)
	if err != nil {
		return err
	}
	defer func() { _ = root.Close() }()
	file, err := os.CreateTemp(work, ".archive-*")
	if err != nil {
		return err
	}
	defer func() { _ = os.Remove(file.Name()) }()
	out := zip.NewWriter(file)
	err = writeArchive(ctx, out, root, src, version, people)
	err = errors.Join(err, out.Close(), file.Sync(), file.Close())
	if err != nil {
		return err
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	// Publish only the complete, synced archive. Never replace an earlier export.
	return os.Link(file.Name(), filepath.Join(work, "local-audio.zip"))
}

func writeArchive(ctx context.Context, out *zip.Writer, root *os.Root, src *Source, version int64, people []Person) error {
	profiles := map[string]string{}
	var ids []string
	for _, person := range people {
		ids = append(ids, person.Account.ID)
		profiles[person.Account.ID] = person.Account.Name
	}
	selected, err := json.Marshal(ids)
	if err != nil {
		return err
	}
	files := map[string]string{}
	counts := map[string]int{}
	for name, query := range archiveQueries(version) {
		rows, err := src.exportRows(ctx, query, string(selected))
		if err != nil {
			return fmt.Errorf("read %s: %w", name, err)
		}
		count, err := archiveRows(out, name, rows, files)
		if err != nil {
			return fmt.Errorf("archive %s: %w", name, err)
		}
		counts[name] = count
	}
	for path, hash := range files {
		if err := archiveAudio(ctx, root, out, path, hash); err != nil {
			return fmt.Errorf("archive audio: %w", err)
		}
	}
	manifest, err := out.Create("manifest.json")
	if err != nil {
		return err
	}
	return json.NewEncoder(manifest).Encode(map[string]any{
		"format": "enzign-local-audio/1", "schema": version, "profiles": profiles,
		"rows": counts, "audioFiles": len(files), "voicesEnabled": false,
	})
}

type exportRows interface {
	Columns() ([]string, error)
	Next() bool
	Scan(...any) error
	Err() error
	Close() error
}

// One JSON object per row. JSON encodes SQLite blobs (book text and timing
// data) as base64. Keep at most one revision in memory at a time.
func archiveRows(out *zip.Writer, name string, rows exportRows, files map[string]string) (int, error) {
	defer func() { _ = rows.Close() }()
	keys, err := rows.Columns()
	if err != nil {
		return 0, err
	}
	entry, err := out.Create(name + ".jsonl")
	if err != nil {
		return 0, err
	}
	enc := json.NewEncoder(entry)
	values := make([]any, len(keys))
	dest := make([]any, len(keys))
	for i := range dest {
		dest[i] = &values[i]
	}
	count := 0
	for rows.Next() {
		if err := rows.Scan(dest...); err != nil {
			return 0, err
		}
		record := make(map[string]any, len(keys))
		for i, k := range keys {
			record[k] = values[i]
		}
		if err := collectAudio(name, record, files); err != nil {
			return 0, err
		}
		if err := enc.Encode(record); err != nil {
			return 0, err
		}
		count++
	}
	return count, rows.Err()
}
