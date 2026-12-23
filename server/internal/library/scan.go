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
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

const scanBatchSize = 128

type scanOptions struct {
	full, acceptLargeRemovals bool
	// files limits the scan to these files in one root, such as an upload.
	files *fileScan
}

func (s *Service) scanLibrary(ctx context.Context, options scanOptions, scan *apigen.LibraryScan) {
	if err := s.prober.Check(ctx); err != nil {
		scan.State = apigen.Failed
		s.log.Debug("ffprobe health check failed", "error", err)
		return
	}
	generation, err := s.store.nextGeneration(ctx)
	if err != nil {
		scan.State = apigen.Failed
		s.log.Debug("could not start library generation", "error", err)
		return
	}
	for _, r := range s.rootList() {
		if ctx.Err() != nil {
			return
		}
		refresh := s.refreshRoot
		if options.files != nil {
			if options.files.rootID != r.id {
				continue
			}
			refresh = s.refreshFiles
		}
		unavailable, err := refresh(ctx, r, generation, options, scan)
		// A root removed during the scan is no longer the scan's business.
		if err != nil && ctx.Err() == nil && !errors.Is(err, errRootRemoved) {
			s.recordRootError(scan, err, unavailable)
		}
	}
}

func (s *Service) refreshRoot(ctx context.Context, r root, generation int64, options scanOptions, scan *apigen.LibraryScan) (bool, error) {
	opened := rootScan{root: r, mayVanish: s.deletes.Load}
	if err := opened.open(); err != nil {
		return true, err
	}
	defer func() { _ = opened.dir.Close() }()
	previous, err := s.store.trackCount(ctx, r.id)
	if err != nil {
		return false, err
	}
	start := *scan.Discovered
	if unavailable, err := s.scanRoot(ctx, &opened, generation, options.full, scan); err != nil {
		return unavailable, err
	}
	if !opened.sameRoot() {
		return true, errRootChanged
	}
	discovered := *scan.Discovered - start
	if discovered*2 < previous && !options.acceptLargeRemovals {
		scan.SuspectRoots = append(scan.SuspectRoots, apigen.LibrarySuspectRoot{
			RootId: r.id, PreviouslyCataloged: previous, Discovered: discovered,
		})
	} else {
		var count int
		err := s.whileRootActive(r.id, func() (err error) {
			count, err = s.store.pruneRoot(ctx, r.id, generation)
			return err
		})
		if err != nil {
			return false, err
		}
		scan.Removed += count
	}
	s.publishScan(*scan)
	return false, nil
}

func (s *Service) scanRoot(ctx context.Context, r *rootScan, generation int64, full bool, scan *apigen.LibraryScan) (bool, error) {
	batch := make([]candidate, 0, scanBatchSize)
	var batchErr error
	err := r.walk(ctx, ".", func(entry candidate) error {
		batch = append(batch, entry)
		count := *scan.Discovered + 1
		scan.Discovered = &count
		s.publishScan(*scan)
		if len(batch) == cap(batch) {
			batchErr = s.indexBatch(ctx, r, generation, batch, full, scan)
			batch = batch[:0]
		}
		return batchErr
	})
	if err != nil {
		return batchErr == nil || errors.Is(err, errRootChanged), err
	}
	if len(batch) != 0 {
		err = s.indexBatch(ctx, r, generation, batch, full, scan)
	}
	return errors.Is(err, errRootChanged), err
}

type probeOutcome struct {
	file       indexedFile
	unchanged  bool
	invalid    bool
	unreadable bool // permission denied: skipped, but an existing row is kept
	gone       bool // deleted by the app during the scan
}

func (s *Service) indexBatch(ctx context.Context, r *rootScan, generation int64, batch []candidate, full bool, scan *apigen.LibraryScan) error {
	prior, err := s.store.batchFiles(ctx, r.id, batch)
	if err != nil {
		return err
	}
	results, err := s.probeBatch(ctx, r, batch, prior, full)
	if err != nil {
		return err
	}
	changes := make([]fileChange, 0, len(batch))
	var added, updated, unchanged, skipped, levelled int
	for _, result := range results {
		file := result.file
		old := prior[file.path]
		switch {
		case result.gone:
		case result.unchanged:
			unchanged++
			changes = append(changes, fileChange{seenID: old.id})
		case result.unreadable:
			skipped++
			if old.id != "" {
				changes = append(changes, fileChange{seenID: old.id})
			}
		case result.invalid:
			skipped++
			if old.id != "" {
				changes = append(changes, fileChange{seenID: old.id, invalid: true})
			}
		default:
			if old.id != "" {
				updated++
			} else {
				added++
			}
			changes = append(changes, fileChange{file: file})
			if file.Tags.GainDB != nil {
				levelled++
			}
		}
	}
	if !r.sameRoot() {
		return errRootChanged
	}
	if len(changes) != 0 {
		if err := s.whileRootActive(r.id, func() error {
			// Deletes wait for this write, so a file still here stays until
			// its row exists, and one already deleted must not get a new row.
			changes = slices.DeleteFunc(changes, func(c fileChange) bool { return c.seenID == "" && r.gone(c.file.path) })
			return s.store.applyBatch(ctx, r.root, generation, changes)
		}); err != nil {
			return err
		}
	}
	scan.Added += added
	scan.Updated += updated
	scan.Unchanged += unchanged
	scan.Skipped += skipped
	if scan.LevelledTracks != nil {
		count := *scan.LevelledTracks + levelled
		scan.LevelledTracks = &count
	}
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
			result, err := s.probePath(ctx, r, entry, prior[entry.path], full)
			if err != nil && ctx.Err() == nil && r.gone(entry.path) {
				result, err = probeOutcome{gone: true}, nil
			}
			results[i] = result
			return err
		})
	}
	return results, workers.Wait()
}

const errAudioChanged serviceError = "audio input changed during scan"

type musicAnalyser interface {
	MusicGain(context.Context, *os.File, probe.Result) *float64
}

func (s *Service) probePath(ctx context.Context, root *rootScan, entry candidate, old catalogFile, full bool) (probeOutcome, error) {
	dir := root.dir
	if err := ctx.Err(); err != nil {
		return probeOutcome{}, err
	}
	nativePath := filepath.FromSlash(entry.path)
	current, err := dir.Lstat(nativePath)
	if err != nil || !sameFile(entry.info, current) {
		return probeOutcome{}, errAudioChanged
	}
	file := indexedFile{path: entry.path, fileStamp: stampFile(current)}
	// One unreadable file must not fail its whole root, which would block
	// pruning there on every scan.
	opened, err := openAudio(dir, nativePath)
	if errors.Is(err, fs.ErrPermission) {
		return probeOutcome{file: file, unreadable: true}, nil
	}
	if err != nil {
		return probeOutcome{}, err
	}
	defer func() { _ = opened.Close() }()
	info, err := opened.Stat()
	if err != nil || !sameFile(current, info) {
		return probeOutcome{}, errAudioChanged
	}
	file.identity, err = fileIdentity(opened, info)
	if err != nil {
		return probeOutcome{}, err
	}
	same := old.id != "" && !old.invalid && !old.reprobe && old.identity != "" &&
		file.fileStamp == old.fileStamp && file.identity == old.identity
	if !full && same {
		return probeOutcome{file: file, unchanged: true}, nil
	}
	file.Result, err = s.prober.ProbeFile(ctx, opened)
	invalid := errors.Is(err, probe.ErrInvalidMedia)
	if errors.Is(err, fs.ErrPermission) {
		return probeOutcome{file: file, unreadable: true}, nil
	}
	if err != nil && !invalid {
		return probeOutcome{}, err
	}
	if analyser, ok := s.prober.(musicAnalyser); ok && !invalid && (old.music || old.id == "" && root.Kind == config.Music) {
		if same && old.gainDB != nil {
			file.Tags.GainDB = old.gainDB
		} else {
			// Keep at most one song decoding alongside playback and metadata probes.
			select {
			case s.analysis <- struct{}{}:
				file.Tags.GainDB = analyser.MusicGain(ctx, opened, file.Result)
				<-s.analysis
			case <-ctx.Done():
				return probeOutcome{}, ctx.Err()
			}
		}
		if err := ctx.Err(); err != nil {
			return probeOutcome{}, err
		}
	}
	after, err := dir.Lstat(nativePath)
	if err != nil || !sameFile(current, after) {
		return probeOutcome{}, errAudioChanged
	}
	identity, err := fileIdentity(opened, after)
	if err != nil || identity != file.identity {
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

// audioExtensions are the file types the scanner indexes.
var audioExtensions = []string{
	".aac", ".aif", ".aiff", ".alac", ".ape", ".flac", ".m4a", ".m4b", ".mp3", ".oga", ".ogg", ".opus", ".wav", ".wma", ".wv",
}

func audioExtension(name string) bool {
	return slices.Contains(audioExtensions, strings.ToLower(filepath.Ext(name)))
}
