package library

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
)

type fileChange struct {
	file indexedFile
	move *moveSource
}

type moveSource struct {
	source *rootScan
	path   string
	catalogFile
	albumRetained bool
	used          bool
}

type moveSources map[string][]*moveSource

func findMoveSources(roots []*rootScan) moveSources {
	sources := make(moveSources)
	retainedAlbums := make(map[string]bool)
	for _, r := range roots {
		for _, path := range r.missing {
			file := r.files[path]
			sources[file.content] = append(sources[file.content], &moveSource{source: r, path: path, catalogFile: file})
		}
		for _, path := range r.paths {
			if id := r.files[path].albumID; id != "" {
				retainedAlbums[id] = true
			}
		}
	}
	for _, candidates := range sources {
		for _, candidate := range candidates {
			candidate.albumRetained = retainedAlbums[candidate.albumID] || candidate.source.empty
		}
	}
	return sources
}

func (sources moveSources) match(ctx context.Context, destination *rootScan, file indexedFile, reserved map[string]bool) (*moveSource, error) {
	var only, sameIdentity *moveSource
	var count, exact int
	for _, candidate := range sources[file.content] {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		identityMatches := file.identity != "" && file.identity == candidate.identity
		if candidate.used || reserved[candidate.id] || (candidate.source.empty && !identityMatches) {
			continue
		}
		if !candidate.source.sameRoot() {
			continue
		}
		if !candidate.wasMoved(destination, file.path) {
			continue
		}
		only, count = candidate, count+1
		if identityMatches {
			sameIdentity, exact = candidate, exact+1
		}
	}
	if exact == 1 {
		return sameIdentity, nil
	}
	if count == 1 {
		return only, nil
	}
	return nil, nil
}

func (source *moveSource) wasMoved(destination *rootScan, path string) bool {
	old, err := source.source.dir.Lstat(filepath.FromSlash(source.path))
	if errors.Is(err, os.ErrNotExist) {
		return true
	}
	// A case-only rename can still resolve at the old spelling on some
	// filesystems, even though discovery found only the new spelling.
	if err != nil || source.source != destination || !strings.EqualFold(source.path, path) {
		return false
	}
	current, err := destination.dir.Lstat(filepath.FromSlash(path))
	return err == nil && os.SameFile(old, current)
}
