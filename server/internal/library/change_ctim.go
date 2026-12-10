//go:build aix || dragonfly || linux || openbsd || solaris

package library

import (
	"fmt"
	"io/fs"
	"syscall"
)

func changeToken(info fs.FileInfo) (string, int64) {
	if stat, ok := info.Sys().(*syscall.Stat_t); ok {
		return fmt.Sprintf("%x:%x", stat.Dev, stat.Ino), stat.Ctim.Nano()
	}
	return "", 0
}
