package library

import (
	"context"
	"slices"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// Summary counts the library's audio files and says whether a scan is running.
func (s *Service) Summary(ctx context.Context) (tracks int, scanning bool, err error) {
	s.mu.Lock()
	scanning = s.done != nil
	s.mu.Unlock()
	tracks, err = s.store.totalTracks(ctx)
	return tracks, scanning, err
}

// ReadableFolder checks a folder someone picked in the folder browser, by the
// rules for library folders, and returns its resolved path. ok is false for a
// folder that can't be used.
func (s *Service) ReadableFolder(path string) (resolved string, ok bool) {
	resolved, err := resolveFolder(s.startPlaces(), path)
	if err != nil || checkReadable(resolved) != nil {
		return "", false
	}
	return resolved, true
}

// SuggestedMusic is the person's own music folder, or empty once the library
// has a music folder or if that one can't be added.
func (s *Service) SuggestedMusic() string {
	roots := s.rootList()
	path, err := musicFolder()
	if err != nil || slices.ContainsFunc(roots, func(r root) bool { return r.Kind == config.Music }) {
		return ""
	}
	resolved, ok := s.ReadableFolder(path)
	if !ok || slices.ContainsFunc(roots, func(r root) bool { return overlaps(r.Path, resolved) }) {
		return ""
	}
	return resolved
}
