package library

import (
	"context"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"

	"golang.org/x/sync/errgroup"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

const scanBatchSize = 128

const errRootChanged serviceError = "library root changed during scan"

type rootScan struct {
	root
	dir     *os.Root
	initial fs.FileInfo
	files   map[string]catalogFile
	paths   []string
	missing []string
	invalid map[string]fingerprint
	empty   bool
	ready   bool
}

func (r *rootScan) sameRoot() bool {
	current, err := os.Lstat(r.Path)
	return err == nil && os.SameFile(r.initial, current)
}

func (s *Service) scanLibrary(ctx context.Context, full bool, scan *apigen.LibraryScan) {
	roots := make([]*rootScan, 0, len(s.roots))
	for _, r := range s.roots {
		if ctx.Err() != nil {
			break
		}
		plan := &rootScan{root: r}
		files, err := s.store.files(ctx, r.id)
		if err != nil {
			s.recordRootError(scan, err, false)
			continue
		}
		plan.files = files
		if err := plan.discover(ctx, func() {
			count := *scan.Discovered + 1
			scan.Discovered = &count
			s.publishScan(*scan)
		}); err != nil {
			if plan.dir != nil {
				_ = plan.dir.Close()
			}
			if ctx.Err() == nil {
				s.recordRootError(scan, err, true)
			}
			continue
		}
		defer func() { _ = plan.dir.Close() }()
		if plan.empty {
			s.recordRootError(scan, errors.New("no audio candidates in previously indexed root"), true)
		}
		roots = append(roots, plan)
	}

	moves := findMoveSources(roots)
	for _, r := range roots {
		if ctx.Err() != nil {
			return
		}
		if r.empty {
			r.files = nil
			continue
		}
		err := s.indexRoot(ctx, r, moves, full, scan)
		r.paths, r.files = nil, nil
		if err != nil {
			if ctx.Err() == nil {
				s.recordRootError(scan, err, errors.Is(err, errRootChanged))
			}
			continue
		}
		r.ready = true
	}
	for _, r := range roots {
		if ctx.Err() != nil {
			return
		}
		if r.ready {
			s.pruneRoot(ctx, r, scan)
		}
	}
	if ctx.Err() == nil {
		if err := pruneGroups(ctx, s.store.db); err != nil && ctx.Err() == nil {
			scan.State = apigen.Failed
			s.log.Debug("could not prune library collections", "error", err)
		}
	}
}

func (r *rootScan) discover(ctx context.Context, found func()) error {
	initial, err := os.Lstat(r.Path)
	if err != nil {
		return err
	}
	if !initial.IsDir() {
		return errors.New("library root must be a directory")
	}
	dir, err := os.OpenRoot(r.Path)
	if err != nil {
		return err
	}
	r.dir, r.initial = dir, initial
	opened, err := dir.Stat(".")
	if err != nil || !os.SameFile(initial, opened) {
		return errRootChanged
	}
	seen := make(map[string]bool)
	if err := fs.WalkDir(dir.FS(), ".", func(path string, entry fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return walkErr
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		if path == "." {
			return nil
		}
		hidden, err := isHidden(entry)
		if err != nil {
			return err
		}
		if hidden && entry.IsDir() {
			return fs.SkipDir
		}
		if !hidden && entry.Type().IsRegular() && audioExtension(entry.Name()) {
			r.paths = append(r.paths, path)
			if _, known := r.files[path]; known {
				seen[path] = true
			}
			found()
		}
		return nil
	}); err != nil {
		return err
	}
	if !r.sameRoot() {
		return errRootChanged
	}
	r.empty = len(r.paths) == 0 && len(r.files) != 0
	for path := range r.files {
		if !seen[path] {
			r.missing = append(r.missing, path)
		}
	}
	return nil
}

type probeOutcome struct {
	file      indexedFile
	unchanged bool
	skipped   bool
	invalid   bool
}

func (s *Service) indexRoot(ctx context.Context, r *rootScan, moves moveSources, full bool, scan *apigen.LibraryScan) error {
	for paths := range slices.Chunk(r.paths, scanBatchSize) {
		if err := ctx.Err(); err != nil {
			return err
		}
		results, err := s.probeBatch(ctx, r, paths, full)
		if err != nil {
			return err
		}
		changes := make([]fileChange, 0, len(paths))
		reserved := make(map[string]bool)
		var added, updated int
		for i, result := range results {
			path := paths[i]
			switch {
			case result.unchanged:
				scan.Unchanged++
			case result.skipped:
				scan.Skipped++
				if result.invalid {
					if r.invalid == nil {
						r.invalid = make(map[string]fingerprint)
					}
					r.invalid[path] = result.file.fingerprint
					r.missing = append(r.missing, path)
				}
			default:
				change := fileChange{file: result.file}
				if _, exists := r.files[path]; !exists {
					change.move, err = moves.match(ctx, r, result.file, reserved)
					if err != nil {
						return err
					}
				}
				switch {
				case change.move != nil:
					reserved[change.move.id] = true
					updated++
				case r.files[path].id != "":
					updated++
				default:
					added++
				}
				changes = append(changes, change)
			}
		}
		if !r.sameRoot() {
			return errRootChanged
		}
		if err := s.store.applyBatch(ctx, r.root, changes); err != nil {
			return err
		}
		for _, change := range changes {
			if change.move != nil {
				change.move.used = true
			}
		}
		scan.Added += added
		scan.Updated += updated
		s.publishScan(*scan)
	}
	return nil
}

func (s *Service) probeBatch(ctx context.Context, r *rootScan, paths []string, full bool) ([]probeOutcome, error) {
	results := make([]probeOutcome, len(paths))
	workers, ctx := errgroup.WithContext(ctx)
	workers.SetLimit(s.workers)
	for i, path := range paths {
		if ctx.Err() != nil {
			break
		}
		workers.Go(func() error {
			result, err := s.probePath(ctx, r.dir, path, r.files[path], full)
			results[i] = result
			return err
		})
	}
	return results, workers.Wait()
}

func (s *Service) probePath(ctx context.Context, dir *os.Root, path string, old catalogFile, full bool) (probeOutcome, error) {
	if err := ctx.Err(); err != nil {
		return probeOutcome{}, err
	}
	skipped := probeOutcome{skipped: true}
	nativePath := filepath.FromSlash(path)
	initial, err := dir.Lstat(nativePath)
	if err != nil || !initial.Mode().IsRegular() {
		return skipped, nil
	}
	fp := fileFingerprint(initial)
	if !full && old.id != "" && fp == old.fingerprint {
		return probeOutcome{unchanged: true}, nil
	}
	file, err := openAudio(dir, nativePath)
	if err != nil {
		return skipped, nil
	}
	defer func() { _ = file.Close() }()
	if opened, err := file.Stat(); err != nil || !sameFile(initial, opened, fp) {
		return skipped, nil
	}
	result, err := s.prober.ProbeFile(ctx, file)
	if ctx.Err() != nil {
		return probeOutcome{}, ctx.Err()
	}
	if errors.Is(err, probe.ErrFFprobeMissing) {
		return probeOutcome{}, err
	}
	invalid := errors.Is(err, probe.ErrInvalidMedia)
	if err != nil && !invalid {
		return skipped, nil
	}
	var content string
	if !invalid {
		content, err = fingerprintContent(file, fp.size, result.Duration)
		if err != nil {
			return skipped, nil
		}
	}
	current, err := dir.Lstat(nativePath)
	if err != nil || !sameFile(initial, current, fp) {
		return skipped, nil
	}
	// Invalidate old metadata only when FFprobe recognized bad media and
	// the pathname still points to the file we opened.
	if invalid {
		skipped.invalid = old.id != ""
		skipped.file.fingerprint = fp
		return skipped, nil
	}
	return probeOutcome{file: indexedFile{path: path, content: content, fingerprint: fp, Result: result}}, nil
}

func (s *Service) pruneRoot(ctx context.Context, r *rootScan, scan *apigen.LibraryScan) {
	for paths := range slices.Chunk(r.missing, scanBatchSize) {
		if ctx.Err() != nil {
			return
		}
		if !r.sameRoot() {
			s.recordRootError(scan, errRootChanged, true)
			return
		}
		confirmed := make([]string, 0, len(paths))
		for _, path := range paths {
			if ctx.Err() != nil {
				return
			}
			info, err := r.dir.Lstat(filepath.FromSlash(path))
			if errors.Is(err, os.ErrNotExist) {
				confirmed = append(confirmed, path)
			} else if err != nil {
				s.recordRootError(scan, err, true)
				return
			} else if invalid, ok := r.invalid[path]; ok && info.Mode().IsRegular() && fileFingerprint(info) == invalid {
				confirmed = append(confirmed, path)
			}
		}
		if len(confirmed) == 0 {
			continue
		}
		count, err := s.store.deleteBatch(ctx, r.root, confirmed)
		if err != nil {
			if ctx.Err() == nil {
				s.recordRootError(scan, err, false)
			}
			return
		}
		scan.Removed += count
		s.publishScan(*scan)
	}
}

func rootName(path string) string {
	name := filepath.Base(path[len(filepath.VolumeName(path)):])
	if name == "." || name == string(filepath.Separator) {
		return "Library"
	}
	return name
}

func audioExtension(name string) bool {
	switch strings.ToLower(filepath.Ext(name)) {
	case ".aac", ".aif", ".aiff", ".alac", ".ape", ".flac", ".m4a", ".m4b", ".mp3", ".oga", ".ogg", ".opus", ".wav", ".wma", ".wv":
		return true
	default:
		return false
	}
}
