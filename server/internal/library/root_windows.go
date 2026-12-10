package library

import (
	"io/fs"
	"os"
	"path/filepath"
	"syscall"
)

const errReparseRoot serviceError = "library root path contains a reparse point"

func checkRootPath(path string) (fs.FileInfo, error) {
	initial, err := os.Lstat(path)
	if err != nil {
		return nil, err
	}
	for name, info := path, initial; ; {
		if attributes, ok := info.Sys().(*syscall.Win32FileAttributeData); ok &&
			attributes.FileAttributes&syscall.FILE_ATTRIBUTE_REPARSE_POINT != 0 {
			return nil, errReparseRoot
		}
		parent := filepath.Dir(name)
		if name == parent {
			return initial, nil
		}
		name = parent
		info, err = os.Lstat(name)
		if err != nil {
			return nil, err
		}
	}
}
