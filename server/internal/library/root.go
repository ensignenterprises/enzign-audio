package library

import (
	"context"
	"errors"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"
)

const errRootChanged serviceError = "library root changed"

type rootScan struct {
	root
	dir     *os.Root
	initial fs.FileInfo
	// mayVanish reports whether this is the library inside an app, which
	// deletes files itself while scans run. Elsewhere, or when nil, a missing
	// file stops the root's scan, since it can mean the storage went away.
	mayVanish func() bool
}

func (r *rootScan) vanished(err error) bool {
	return errors.Is(err, fs.ErrNotExist) && r.deletesOwnFiles()
}

func (r *rootScan) deletesOwnFiles() bool { return r.mayVanish != nil && r.mayVanish() }

// gone reports whether the app deleted a file since the scan found it.
func (r *rootScan) gone(path string) bool {
	if !r.deletesOwnFiles() { // Servers call this with the roots locked, so skip the disk.
		return false
	}
	_, err := r.dir.Lstat(filepath.FromSlash(path))
	return r.vanished(err)
}

func (r *rootScan) open() error {
	// An app-added root was resolved inside a starting place when it was
	// added. A symbolic link swapped in for one of its folders since then
	// must not redirect the scan elsewhere.
	if !r.managed && !unlinkedPath(r.Path) {
		return errRootChanged
	}
	initial, err := checkRootPath(r.Path)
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
	opened, err := dir.Stat(".")
	if err != nil || !os.SameFile(initial, opened) || (!r.managed && !sameUnlinkedDir(r.Path, opened)) {
		_ = dir.Close()
		return errRootChanged
	}
	r.dir, r.initial = dir, initial
	return nil
}

func (r *rootScan) sameRoot() bool {
	current, err := os.Lstat(r.Path)
	return err == nil && current.IsDir() && os.SameFile(r.initial, current)
}

type candidate struct {
	path string
	info fs.FileInfo
}

// walk streams bounded directory reads through the root handle. The callback
// can commit a batch before the rest of the directory has even been read.
func (r *rootScan) walk(ctx context.Context, path string, found func(candidate) error) error {
	initial, err := r.dir.Lstat(filepath.FromSlash(path))
	if err != nil {
		return err
	}
	if !initial.IsDir() || (path == "." && !os.SameFile(r.initial, initial)) {
		return errRootChanged
	}
	dir, err := openDirectory(r.dir, filepath.FromSlash(path))
	if err != nil {
		return err
	}
	defer func() { _ = dir.Close() }()
	opened, err := dir.Stat()
	if err != nil || !os.SameFile(initial, opened) {
		return errRootChanged
	}
	for {
		if err := ctx.Err(); err != nil {
			return err
		}
		entries, err := dir.ReadDir(scanBatchSize)
		if err != nil && !errors.Is(err, io.EOF) {
			return err
		}
		slices.SortFunc(entries, func(a, b fs.DirEntry) int { return strings.Compare(a.Name(), b.Name()) })
		for _, entry := range entries {
			if err := r.visit(ctx, path, entry, found); err != nil {
				return err
			}
		}
		if errors.Is(err, io.EOF) {
			return nil
		}
	}
}

func (r *rootScan) visit(ctx context.Context, parent string, entry fs.DirEntry, found func(candidate) error) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	hidden, err := isHidden(entry)
	if err != nil || hidden {
		return err
	}
	path := entry.Name()
	if parent != "." {
		path = parent + "/" + path
	}
	if entry.IsDir() {
		if err := r.walk(ctx, path, found); !r.vanished(err) {
			return err
		}
		return nil
	}
	if !entry.Type().IsRegular() || !audioExtension(entry.Name()) {
		return nil
	}
	info, err := r.dir.Lstat(filepath.FromSlash(path))
	if r.vanished(err) {
		return nil
	}
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() {
		return nil
	}
	return found(candidate{path, info})
}
