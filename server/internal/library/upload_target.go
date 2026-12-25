package library

import (
	"context"
	"slices"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// UploadRoot is a library folder that can take uploaded files.
type UploadRoot struct {
	ID   string
	Path string
	Kind config.LibraryKind
}

// UploadRoots lists the library folders the server can read now.
func (s *Service) UploadRoots() []UploadRoot {
	var list []UploadRoot
	for _, r := range s.rootList() {
		if rootAvailable(r) {
			list = append(list, UploadRoot{ID: r.id, Path: r.Path, Kind: r.Kind})
		}
	}
	return list
}

// AudioExtensions lists the lowercase file extensions the scanner indexes.
func (s *Service) AudioExtensions() []string { return slices.Clone(audioExtensions) }

// FilesOfSize lists a library folder's playable files of exactly size bytes,
// by root-relative path, so an upload can tell whether it is already here.
func (s *Service) FilesOfSize(ctx context.Context, rootID string, size int64) ([]string, error) {
	return s.store.filesOfSize(ctx, rootID, size)
}
