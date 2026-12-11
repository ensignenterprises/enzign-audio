//go:build unix

package main

import (
	"net"
	"syscall"
)

// listenPrivate creates the socket with mode 0600 from the start. It runs
// before the server starts other goroutines that create files.
func listenPrivate(path string) (net.Listener, error) {
	old := syscall.Umask(0o177)
	defer syscall.Umask(old)
	return net.Listen("unix", path)
}
