package library

import (
	"context"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

type scanCounts struct {
	added, updated, removed, unchanged, skipped int
}

func (s *Service) scanRoot(ctx context.Context, root root) (scanCounts, error) {
	var counts scanCounts
	if err := ctx.Err(); err != nil {
		return counts, err
	}
	initial, err := os.Lstat(root.Path)
	if err != nil {
		return counts, err
	}
	if !initial.IsDir() {
		return counts, errors.New("library root must be a directory")
	}
	missing, err := s.store.fingerprints(ctx, root.id)
	if err != nil {
		return counts, err
	}
	var changed []indexedFile
	err = filepath.WalkDir(root.Path, func(path string, entry fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return walkErr
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		if path == root.Path {
			return nil
		}
		hidden, err := isHidden(entry)
		if err != nil {
			return err
		}
		if hidden {
			if entry.IsDir() {
				return fs.SkipDir
			}
			return nil
		}
		if !entry.Type().IsRegular() || !audioExtension(entry.Name()) {
			return nil
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		if !info.Mode().IsRegular() {
			return nil
		}
		rel, err := filepath.Rel(root.Path, path)
		if err != nil {
			return err
		}
		rel = filepath.ToSlash(rel)
		fp := fileFingerprint(info)
		old, exists := missing[rel]
		if exists && old == fp {
			counts.unchanged++
			delete(missing, rel)
			return nil
		}

		result, err := s.prober.Probe(ctx, path)
		if err := ctx.Err(); err != nil {
			return err
		}
		if errors.Is(err, probe.ErrFFprobeMissing) {
			return err
		}
		// Only invalidate old metadata when FFprobe recognized bad media and
		// the file stayed put. A transient failure should be retried later.
		if !sameFile(path, info, fp) || (err != nil && !errors.Is(err, probe.ErrInvalidMedia)) {
			counts.skipped++
			delete(missing, rel)
			return nil
		}
		if errors.Is(err, probe.ErrInvalidMedia) {
			counts.skipped++
			return nil
		}
		delete(missing, rel)
		changed = append(changed, indexedFile{path: rel, fingerprint: fp, Result: result})
		if exists {
			counts.updated++
		} else {
			counts.added++
		}
		return nil
	})
	if err != nil {
		return counts, err
	}
	current, err := os.Lstat(root.Path)
	if err != nil || !os.SameFile(initial, current) {
		return counts, errors.New("library root changed during scan")
	}
	counts.removed = len(missing)
	return counts, s.store.apply(ctx, root, changed, missing)
}

func fileFingerprint(info fs.FileInfo) fingerprint {
	return fingerprint{size: info.Size(), mtime: info.ModTime().UnixNano()}
}

func sameFile(path string, before fs.FileInfo, fp fingerprint) bool {
	current, err := os.Lstat(path)
	return err == nil && os.SameFile(before, current) && fileFingerprint(current) == fp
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
