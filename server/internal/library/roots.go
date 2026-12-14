package library

import (
	"context"
	"errors"
	"io"
	"os"
	"path/filepath"
	"slices"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

const (
	errRootRemoved serviceError = "library root was removed"
	errRootKind    serviceError = "Kind must be music or spoken"
	errRootOverlap serviceError = "This folder is already in the library, or contains or sits inside a library folder"
	errRootManaged serviceError = "This folder is set in the server's start-up settings. Change it there"
)

// Root sources, stored in library_roots.source (ADR 0014).
const (
	sourceConfig = "config"
	sourceOwner  = "owner"
)

// overlapsConfigured reports whether an app-added path equals, contains or
// sits inside a start-up root, which would index the same files twice.
// Start-up paths are compared as written and with links resolved.
func overlapsConfigured(roots []config.LibraryRoot, path string) bool {
	return slices.ContainsFunc(roots, func(r config.LibraryRoot) bool { return overlaps(r.Path, path) })
}

// rootList returns a copy of the active roots.
func (s *Service) rootList() []root {
	s.rootsMu.RLock()
	defer s.rootsMu.RUnlock()
	return slices.Clone(s.roots)
}

// whileRootActive runs a catalog write for a root unless the root was removed.
// Removal waits for the write, so a scan never writes to a deleted root.
func (s *Service) whileRootActive(id string, write func() error) error {
	s.rootsMu.RLock()
	defer s.rootsMu.RUnlock()
	if !slices.ContainsFunc(s.roots, func(r root) bool { return r.id == id }) {
		return errRootRemoved
	}
	return write()
}

// addRoot adds a folder chosen in an app. The path must resolve to a readable
// folder inside a starting place and must not overlap an existing root.
func (s *Service) addRoot(ctx context.Context, path string, kind config.LibraryKind) (root, error) {
	if kind != config.Music && kind != config.Spoken {
		return root{}, errRootKind
	}
	resolved, err := resolveFolder(s.startPlaces(), path)
	if err != nil {
		return root{}, err
	}
	if err := checkReadable(resolved); err != nil {
		return root{}, err
	}
	s.rootsMu.Lock()
	defer s.rootsMu.Unlock()
	for _, existing := range s.roots {
		if overlaps(existing.Path, resolved) {
			return root{}, errRootOverlap
		}
	}
	added, err := s.store.addRoot(ctx, config.LibraryRoot{Path: resolved, Kind: kind})
	if err != nil {
		return root{}, err
	}
	s.roots = append(s.roots, added)
	s.requestScan()
	return added, nil
}

// removeRoot removes an app-added root and its catalog entries.
func (s *Service) removeRoot(ctx context.Context, id string) error {
	s.rootsMu.Lock()
	defer s.rootsMu.Unlock()
	i := slices.IndexFunc(s.roots, func(r root) bool { return r.id == id })
	switch {
	case i < 0:
		return errNotFound
	case s.roots[i].managed:
		return errRootManaged
	}
	if err := s.store.removeRoot(ctx, id); err != nil {
		return err
	}
	s.roots = slices.Delete(s.roots, i, i+1)
	return nil
}

// overlaps reports whether a root at existing and a folder at candidate would
// index the same files. Existing paths are compared as written and resolved.
func overlaps(existing, candidate string) bool {
	paths := []string{existing}
	if resolved, err := filepath.EvalSymlinks(existing); err == nil && resolved != existing {
		paths = append(paths, resolved)
	}
	for _, p := range paths {
		if within(p, candidate) || within(candidate, p) {
			return true
		}
	}
	return false
}

// rootAvailable reports whether the scanner could open the root now.
func rootAvailable(r root) bool {
	if !r.managed && !unlinkedPath(r.Path) {
		return false
	}
	info, err := checkRootPath(r.Path)
	return err == nil && info.IsDir() && checkReadable(r.Path) == nil
}

func checkReadable(path string) error {
	dir, err := os.Open(path) //nolint:gosec // a library root or a folder resolved by resolveFolder
	if err != nil {
		return errFolderUnreadable
	}
	defer func() { _ = dir.Close() }()
	if _, err := dir.ReadDir(1); err != nil && !errors.Is(err, io.EOF) {
		return errFolderUnreadable
	}
	return nil
}
