package library

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// TrackFile is one playable indexed file, for tools that match files by
// path or content, such as an importer. Path is absolute.
type TrackFile struct {
	ID         string
	Path       string
	AlbumID    string
	BookID     string
	Size       int64
	DurationMS int64
	Title      string
	Artist     string
	Collection string
}

// TrackFiles lists every playable indexed file. It reads the index only, so
// it works without starting the library service or a scan.
func TrackFiles(ctx context.Context, database *db.DB) ([]TrackFile, error) {
	return store{db: database}.trackFiles(ctx)
}
