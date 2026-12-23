package library

import (
	"context"
	"errors"
	"io/fs"
	"path"
	"path/filepath"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

const errNoDeletes serviceError = "Apps can't delete files on a server. Delete them in the library folder on the server"

// Relocate keeps the catalog of the library inside an app when the system
// moves the app's storage, as iOS may on an update. Each kind has one folder
// there, so the kind identifies it. Call it before New.
func Relocate(ctx context.Context, database *db.DB, roots []config.LibraryRoot) error {
	return store{db: database}.relocate(ctx, roots)
}

// KeepOnDevice marks the library as the app's own: the app may delete what it
// imported, and folder browsing stays inside dir. Call it before serving HTTP.
func (s *Service) KeepOnDevice(dir string) {
	s.deletes.Store(true)
	s.places = func() []place { return []place{{name: filepath.Base(dir), path: dir}} }
	s.onlyConfiguredPlaces = true
}

// deleteTrack deletes an imported file, then its catalog entry. It holds the
// roots lock, and a scan checks under the same lock that a file still exists,
// so a running scan can't write the entry back.
func (s *Service) deleteTrack(ctx context.Context, id string) error {
	if !s.deletes.Load() {
		return errNoDeletes
	}
	s.rootsMu.Lock()
	defer s.rootsMu.Unlock()
	track, err := s.store.playbackTrack(ctx, id)
	if errors.Is(err, ErrPlaybackNotFound) {
		return errNotFound
	}
	if err != nil {
		return err
	}
	var r rootScan
	r.Path = track.root
	if err := r.open(); err != nil {
		return err
	}
	defer func() { _ = r.dir.Close() }()
	if err := r.dir.Remove(filepath.FromSlash(track.path)); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	// Remove folders this leaves empty. Remove refuses the others.
	for dir := path.Dir(track.path); dir != "."; dir = path.Dir(dir) {
		if r.dir.Remove(filepath.FromSlash(dir)) != nil {
			break
		}
	}
	return s.store.deleteTrack(ctx, id)
}
