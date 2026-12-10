//go:build !windows

package library

import (
	"io/fs"
	"os"
)

func checkRootPath(path string) (fs.FileInfo, error) { return os.Lstat(path) }
