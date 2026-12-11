//go:build windows

package main

import "net"

// listenPrivate relies on the data directory's permissions, as the
// database does on Windows.
func listenPrivate(path string) (net.Listener, error) {
	return net.Listen("unix", path)
}
