package library

import (
	"io/fs"
	"strings"
	"syscall"
)

func isHidden(entry fs.DirEntry) (bool, error) {
	if strings.HasPrefix(entry.Name(), ".") {
		return true, nil
	}
	info, err := entry.Info()
	if err != nil {
		return false, err
	}
	data, ok := info.Sys().(*syscall.Win32FileAttributeData)
	return ok && data.FileAttributes&syscall.FILE_ATTRIBUTE_HIDDEN != 0, nil
}
