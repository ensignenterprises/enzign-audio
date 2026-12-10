//go:build unix

package library

import (
	"os"
	"syscall"
)

func openAudio(dir *os.Root, path string) (*os.File, error) {
	// A regular file can be swapped for a FIFO between Lstat and Open.
	return dir.OpenFile(path, os.O_RDONLY|syscall.O_NONBLOCK, 0)
}

func openDirectory(dir *os.Root, path string) (*os.File, error) {
	return dir.OpenFile(path, os.O_RDONLY|syscall.O_DIRECTORY|syscall.O_NOFOLLOW, 0)
}
