//go:build aix || dragonfly || linux || openbsd || solaris

package library

import (
	"io/fs"
	"syscall"
)

func changeTime(info fs.FileInfo) int64 {
	if stat, ok := info.Sys().(*syscall.Stat_t); ok {
		return stat.Ctim.Nano()
	}
	return 0
}
