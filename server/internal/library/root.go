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
	dir      *os.Root
	initial  fs.FileInfo
	identity string
}

func (r *rootScan) open(identity func(*os.Root, fs.FileInfo) (string, error)) error {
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
	r.dir, r.initial = dir, initial
	opened, err := dir.Stat(".")
	if err != nil || !os.SameFile(initial, opened) {
		return errRootChanged
	}
	r.identity, err = identity(dir, opened)
	return err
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
		return r.walk(ctx, path, found)
	}
	if !entry.Type().IsRegular() || !audioExtension(entry.Name()) {
		return nil
	}
	info, err := r.dir.Lstat(filepath.FromSlash(path))
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() {
		return nil
	}
	return found(candidate{path, info})
}
