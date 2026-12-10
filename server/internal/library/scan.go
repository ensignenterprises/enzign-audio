package library

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"

	"golang.org/x/sync/errgroup"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

const scanBatchSize = 128

type scanOptions struct {
	full, acceptRootChanges bool
}

func (s *Service) scanLibrary(ctx context.Context, options scanOptions, scan *apigen.LibraryScan) {
	generation, err := s.store.nextGeneration(ctx)
	if err != nil {
		scan.State = apigen.Failed
		s.log.Debug("could not start library generation", "error", err)
		return
	}
	roots := make([]*rootScan, 0, len(s.roots))
	byID := make(map[string]*rootScan, len(s.roots))
	for _, r := range s.roots {
		if ctx.Err() != nil {
			return
		}
		lastIdentity, err := s.store.rootIdentity(ctx, r.id)
		if err != nil {
			s.recordRootError(scan, err, false)
			continue
		}
		opened := &rootScan{root: r}
		err = opened.open(s.rootIdentity)
		if opened.dir != nil {
			defer func() { _ = opened.dir.Close() }()
		}
		if err == nil && lastIdentity != "" && opened.identity != lastIdentity && !options.acceptRootChanges {
			err = errRootChanged
		}
		if err != nil {
			s.recordRootError(scan, err, true)
			continue
		}
		roots = append(roots, opened)
		byID[r.id] = opened
	}

	for _, r := range roots {
		if ctx.Err() != nil {
			return
		}
		unavailable, err := s.scanRoot(ctx, r, byID, generation, options.full, scan)
		if err != nil && ctx.Err() == nil {
			s.recordRootError(scan, err, unavailable)
		}
	}
	if ctx.Err() != nil || scan.FailedRoots != 0 {
		return
	}
	for _, r := range roots {
		if !r.sameRoot() {
			s.recordRootError(scan, errRootChanged, true)
		}
	}
	if scan.FailedRoots != 0 {
		return
	}
	count, err := s.store.finishScan(ctx, roots, generation)
	if err != nil {
		scan.State = apigen.Failed
		s.log.Debug("could not finalize library generation", "error", err)
		return
	}
	scan.Removed += count
}

func (s *Service) scanRoot(ctx context.Context, r *rootScan, roots map[string]*rootScan, generation int64, full bool, scan *apigen.LibraryScan) (bool, error) {
	batch := make([]candidate, 0, scanBatchSize)
	var batchErr error
	err := r.walk(ctx, ".", func(entry candidate) error {
		batch = append(batch, entry)
		count := *scan.Discovered + 1
		scan.Discovered = &count
		s.publishScan(*scan)
		if len(batch) == cap(batch) {
			batchErr = s.indexBatch(ctx, r, roots, generation, batch, full, scan)
			batch = batch[:0]
		}
		return batchErr
	})
	if err != nil {
		return batchErr == nil || errors.Is(err, errRootChanged), err
	}
	if len(batch) != 0 {
		err = s.indexBatch(ctx, r, roots, generation, batch, full, scan)
	}
	return errors.Is(err, errRootChanged), err
}

type probeOutcome struct {
	file      indexedFile
	unchanged bool
	invalid   bool
}

func (s *Service) indexBatch(ctx context.Context, r *rootScan, roots map[string]*rootScan, generation int64, batch []candidate, full bool, scan *apigen.LibraryScan) error {
	prior, err := s.store.batchFiles(ctx, r.id, batch)
	if err != nil {
		return err
	}
	results, err := s.probeBatch(ctx, r, batch, prior, full)
	if err != nil {
		return err
	}
	changes := make([]fileChange, 0, len(batch))
	reserved := make(map[string]bool)
	var added, updated, unchanged, skipped int
	for _, result := range results {
		file := result.file
		old := prior[file.path]
		switch {
		case result.unchanged:
			unchanged++
			changes = append(changes, fileChange{seenID: old.id})
		case result.invalid:
			skipped++
			if old.id != "" {
				changes = append(changes, fileChange{seenID: old.id, invalid: true})
			}
		default:
			change := fileChange{file: file}
			if old.id == "" {
				change.move, err = s.matchMove(ctx, r, roots, file, reserved)
				if err != nil {
					return err
				}
			}
			switch {
			case change.move != nil:
				reserved[change.move.id] = true
				change.moveAlbum, err = s.canMoveAlbum(ctx, r, roots, change)
				if err != nil {
					return err
				}
				updated++
			case old.id != "":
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
	if len(changes) != 0 {
		if err := s.store.applyBatch(ctx, r.root, generation, changes); err != nil {
			return err
		}
	}
	scan.Added += added
	scan.Updated += updated
	scan.Unchanged += unchanged
	scan.Skipped += skipped
	s.publishScan(*scan)
	return nil
}

func (s *Service) probeBatch(ctx context.Context, r *rootScan, batch []candidate, prior map[string]catalogFile, full bool) ([]probeOutcome, error) {
	results := make([]probeOutcome, len(batch))
	workers, ctx := errgroup.WithContext(ctx)
	workers.SetLimit(s.workers)
	for i, entry := range batch {
		if ctx.Err() != nil {
			break
		}
		workers.Go(func() error {
			result, err := s.probePath(ctx, r.dir, entry, prior[entry.path], full)
			results[i] = result
			return err
		})
	}
	return results, workers.Wait()
}

const errAudioChanged serviceError = "audio input changed during scan"

func (s *Service) probePath(ctx context.Context, dir *os.Root, entry candidate, old catalogFile, full bool) (probeOutcome, error) {
	if err := ctx.Err(); err != nil {
		return probeOutcome{}, err
	}
	nativePath := filepath.FromSlash(entry.path)
	current, err := dir.Lstat(nativePath)
	if err != nil || !sameFile(entry.info, current) {
		return probeOutcome{}, errAudioChanged
	}
	file := indexedFile{path: entry.path, fileStamp: stampFile(current)}
	if !full && old.id != "" && !old.invalid && file.fileStamp == old.fileStamp {
		return probeOutcome{file: file, unchanged: true}, nil
	}
	opened, err := openAudio(dir, nativePath)
	if err != nil {
		return probeOutcome{}, err
	}
	defer func() { _ = opened.Close() }()
	if info, err := opened.Stat(); err != nil || !sameFile(current, info) {
		return probeOutcome{}, errAudioChanged
	}
	file.Result, err = s.prober.ProbeFile(ctx, opened)
	invalid := errors.Is(err, probe.ErrInvalidMedia)
	if err != nil && !invalid {
		return probeOutcome{}, err
	}
	after, err := dir.Lstat(nativePath)
	if err != nil || !sameFile(current, after) {
		return probeOutcome{}, errAudioChanged
	}
	return probeOutcome{file: file, invalid: invalid}, nil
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
