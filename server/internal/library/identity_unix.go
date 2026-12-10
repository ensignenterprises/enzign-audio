//go:build unix

package library

import (
	"fmt"
	"io/fs"
	"os"
	"syscall"
)

func fileIdentity(_ *os.File, info fs.FileInfo) (string, error) {
	stat, ok := info.Sys().(*syscall.Stat_t)
	if !ok {
		return "", ErrPlaybackChanged
	}
	return fmt.Sprintf("%x:%x", stat.Dev, stat.Ino), nil
}
