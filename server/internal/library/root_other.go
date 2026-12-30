//go:build !windows

package library

import (
	"io/fs"
	"os"
	"path/filepath"
)

func checkRootPath(path string) (fs.FileInfo, error) { return os.Lstat(path) }

// unlinkedPath reports whether no component of the absolute, clean path is
// a symbolic link.
func unlinkedPath(path string) bool {
	resolved, err := filepath.EvalSymlinks(path)
	return err == nil && resolved == path
}
