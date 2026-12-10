//go:build !unix && !windows

package library

import (
	"io/fs"
	"os"
)

func checkRootPath(path string) (fs.FileInfo, error) { return os.Lstat(path) }

func rootIdentity(*os.Root, fs.FileInfo) (string, error) { return "", nil }
