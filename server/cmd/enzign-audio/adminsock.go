package main

import (
	"errors"
	"fmt"
	"io/fs"
	"net"
	"os"
	"path/filepath"
	"time"
)

// adminSocket is the private socket that acts as the local administrator
// (ADR 0012).
func adminSocket(dataDir string) string { return filepath.Join(dataDir, "admin.sock") }

// listen binds TCP addresses with net.Listen and the admin socket with
// listenAdmin.
func listen(network, address string) (net.Listener, error) {
	if network == "unix" {
		return listenAdmin(address)
	}
	return net.Listen(network, address)
}

// listenAdmin binds the admin socket readable only by the server's user.
// It replaces a socket left by a server that stopped, but refuses one that
// still answers, so a second server can't take over the first one's socket.
func listenAdmin(path string) (net.Listener, error) {
	if c, err := net.DialTimeout("unix", path, time.Second); err == nil {
		_ = c.Close()
		return nil, fmt.Errorf("%s is in use: is another server running with this data directory?", path)
	}
	switch info, err := os.Lstat(path); {
	case errors.Is(err, fs.ErrNotExist):
	case err != nil:
		return nil, err
	case info.Mode().Type() != fs.ModeSocket:
		return nil, fmt.Errorf("%s exists and is not a socket", path)
	default:
		if err := os.Remove(path); err != nil {
			return nil, err
		}
	}
	// The data directory is private when the server creates it; the mode
	// also covers one created by hand. Windows relies on the directory.
	return listenPrivate(path)
}
