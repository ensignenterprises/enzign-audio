package config

import (
	"errors"
	"path/filepath"
	"strings"
)

// LibraryKind describes how a root's audio files are grouped.
type LibraryKind string

const (
	// Music groups tracks into albums and artists.
	Music LibraryKind = "music"
	// Spoken groups parts into audiobooks and stories.
	Spoken LibraryKind = "spoken"
)

// LibraryRoot is an absolute local folder and its media kind.
type LibraryRoot struct {
	Path string
	Kind LibraryKind
}

func parseLibraryRoots(values []string) ([]LibraryRoot, error) {
	var roots []LibraryRoot
	seen := make(map[string]bool, len(values))
	for _, value := range values {
		kind, path, ok := strings.Cut(value, "=")
		if !ok || strings.TrimSpace(path) == "" || (LibraryKind(kind) != Music && LibraryKind(kind) != Spoken) {
			return nil, errors.New("config: library root must be music=PATH or spoken=PATH")
		}
		path, err := filepath.Abs(path)
		if err != nil {
			return nil, errors.New("config: could not resolve a library root")
		}
		if seen[path] {
			return nil, errors.New("config: duplicate library root")
		}
		seen[path] = true
		roots = append(roots, LibraryRoot{Kind: LibraryKind(kind), Path: path})
	}
	return roots, nil
}
