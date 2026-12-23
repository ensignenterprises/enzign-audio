package library

import (
	"context"
	"crypto/rand"
	"io/fs"
	"path"
	"path/filepath"
	"strings"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const errFilePath serviceError = "File paths must be relative audio paths inside the library folder"

// fileScan names files, relative to one root with "/" separators, to index
// without walking or pruning the rest of the root.
type fileScan struct {
	rootID string
	paths  []string
}

// IndexFiles indexes new or changed files in a root, such as an upload,
// without walking the rest of the library. When a scan is already running,
// a full scan is queued after it instead, which also finds the files.
func (s *Service) IndexFiles(rootID string, paths []string) (apigen.LibraryScan, error) {
	for _, p := range paths {
		if !validRelativePath(p) || !audioExtension(p) {
			return apigen.LibraryScan{}, errFilePath
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.done != nil {
		s.rescan = true
		if s.queuedScan == nil {
			s.queuedScan = &apigen.LibraryScan{
				Id: rand.Text(), State: apigen.Running, StartedAt: time.Now().UTC(),
			}
		}
		return *s.queuedScan, nil
	}
	return s.startScanLocked(scanOptions{files: &fileScan{rootID: rootID, paths: paths}})
}

func validRelativePath(p string) bool {
	return p != "" && !strings.HasPrefix(p, "/") && !strings.Contains(p, `\`) && path.Clean(p) == p &&
		p != "." && !strings.HasPrefix(p, "../") && p != ".." && filepath.IsLocal(filepath.FromSlash(p))
}

// refreshFiles indexes the scan's files in r through the root handle, so a
// path cannot leave the root. Nothing is pruned.
func (s *Service) refreshFiles(ctx context.Context, r root, generation int64, options scanOptions, scan *apigen.LibraryScan) (bool, error) {
	opened := rootScan{root: r, mayVanish: s.deletes.Load}
	if err := opened.open(); err != nil {
		return true, err
	}
	defer func() { _ = opened.dir.Close() }()
	batch := make([]candidate, 0, len(options.files.paths))
	for _, p := range options.files.paths {
		info, err := opened.dir.Lstat(filepath.FromSlash(p))
		if opened.vanished(err) {
			continue
		}
		if err != nil {
			return false, err
		}
		if info.Mode()&fs.ModeType != 0 {
			continue
		}
		batch = append(batch, candidate{path: p, info: info})
	}
	count := *scan.Discovered + len(batch)
	scan.Discovered = &count
	if len(batch) == 0 {
		return false, nil
	}
	return false, s.indexBatch(ctx, &opened, generation, batch, options.full, scan)
}
