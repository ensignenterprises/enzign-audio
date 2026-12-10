package library

import (
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"runtime"
	"syscall"

	"golang.org/x/sys/windows"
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

func rootIdentity(dir *os.Root, _ fs.FileInfo) (string, error) {
	file, err := dir.Open(".")
	if err != nil {
		return "", err
	}
	defer func() { _ = file.Close() }()
	var info windows.ByHandleFileInformation
	err = windows.GetFileInformationByHandle(windows.Handle(file.Fd()), &info)
	runtime.KeepAlive(file)
	if err != nil {
		return "", err
	}
	return fmt.Sprintf("%x:%08x%08x", info.VolumeSerialNumber, info.FileIndexHigh, info.FileIndexLow), nil
}
