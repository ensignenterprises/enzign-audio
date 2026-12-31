package library

import (
	"fmt"
	"io/fs"
	"os"
	"unsafe"

	"golang.org/x/sys/windows"
)

func fileIdentity(file *os.File, _ fs.FileInfo) (string, error) {
	raw, err := file.SyscallConn()
	if err != nil {
		return "", err
	}
	var id struct {
		Volume uint64
		FileID [16]byte
	}
	var basic struct {
		CreationTime, LastAccessTime, LastWriteTime, ChangeTime int64
		Attributes, Padding                                     uint32
	}
	var statErr error
	if err := raw.Control(func(fd uintptr) {
		h := windows.Handle(fd)
		statErr = windows.GetFileInformationByHandleEx(h, windows.FileIdInfo, (*byte)(unsafe.Pointer(&id)), uint32(unsafe.Sizeof(id))) // #nosec G103 -- the structs match the ones Windows fills in.
		if statErr == nil {
			statErr = windows.GetFileInformationByHandleEx(h, windows.FileBasicInfo, (*byte)(unsafe.Pointer(&basic)), uint32(unsafe.Sizeof(basic))) // #nosec G103 -- the structs match the ones Windows fills in.
		}
	}); err != nil {
		return "", err
	}
	if statErr != nil {
		return "", statErr
	}
	return fmt.Sprintf("%x:%x:%x", id.Volume, id.FileID, basic.ChangeTime), nil
}
