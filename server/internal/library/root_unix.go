//go:build unix

package library

import (
	"io/fs"
	"os"
)

func checkRootPath(path string) (fs.FileInfo, error) { return os.Lstat(path) }

func rootIdentity(_ *os.Root, info fs.FileInfo) (string, error) {
	identity, _ := changeToken(info)
	return identity, nil
}
