package library

import (
	"context"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"syscall"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

type fileChange struct {
	file      indexedFile
	move      *catalogFile
	moveAlbum bool
	seenID    string
	invalid   bool
}

func (s *Service) matchMove(ctx context.Context, destination *rootScan, roots map[string]*rootScan, file indexedFile, reserved map[string]bool) (*catalogFile, error) {
	if file.identity == "" {
		return nil, nil
	}
	var match *catalogFile
	err := s.store.visitIdentity(ctx, file.identity, func(old catalogFile) (bool, error) {
		source := roots[old.rootID]
		if source == nil || reserved[old.id] || !source.sameRoot() {
			return true, nil
		}
		// A surviving hard link keeps its own row. A different file at the
		// source path still permits the original inode to have moved.
		present, err := source.hasFile(old)
		if present && source == destination && strings.EqualFold(old.path, file.path) {
			present, err = source.hasSpelling(old.path, file.path)
		}
		if err != nil || present {
			return err == nil, err
		}
		if match != nil {
			match = nil // Multiple missing links make the original path ambiguous.
			return false, nil
		}
		match = &old
		return true, nil
	})
	return match, err
}

func (r *rootScan) hasFile(file catalogFile) (bool, error) {
	info, err := r.dir.Lstat(filepath.FromSlash(file.path))
	if errors.Is(err, os.ErrNotExist) || errors.Is(err, syscall.ENOTDIR) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	identity, _ := changeToken(info)
	return info.Mode().IsRegular() && identity == file.identity, nil
}

// A case-only rename can resolve under both names on case-insensitive
// filesystems. Inspect the first differently spelled directory entry.
func (r *rootScan) hasSpelling(old, current string) (bool, error) {
	parent := "."
	for name := range strings.SplitSeq(old, "/") {
		other, rest, _ := strings.Cut(current, "/")
		current = rest
		if name != other {
			dir, err := openDirectory(r.dir, filepath.FromSlash(parent))
			if err != nil {
				return false, err
			}
			defer func() { _ = dir.Close() }()
			for {
				names, err := dir.Readdirnames(scanBatchSize)
				for _, candidate := range names {
					if candidate == name {
						return true, nil
					}
				}
				if errors.Is(err, io.EOF) {
					return false, nil
				}
				if err != nil {
					return false, err
				}
			}
		}
		parent = filepath.Join(parent, name)
	}
	return true, nil
}

func (s *Service) canMoveAlbum(ctx context.Context, destination *rootScan, roots map[string]*rootScan, change fileChange) (bool, error) {
	old := change.move
	if old.albumID == "" || destination.Kind != config.Music || old.albumKey == change.file.collection(destination.root).key {
		return false, nil
	}
	retained := false
	err := s.store.visitAlbum(ctx, old.albumID, old.id, func(file catalogFile) (bool, error) {
		source := roots[file.rootID]
		if source == nil || !source.sameRoot() {
			retained = true
			return false, nil
		}
		var err error
		retained, err = source.hasFile(file)
		return !retained && err == nil, err
	})
	return !retained, err
}
