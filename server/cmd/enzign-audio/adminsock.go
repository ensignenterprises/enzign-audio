package main

import (
	"errors"
	"fmt"
	"io/fs"
	"net"
	"os"
	"path/filepath"
	"sync"

	"github.com/gofrs/flock"
)

// adminSocket is the private socket that acts as the local administrator
// (ADR 0012). The path is absolute: on Linux a relative name starting with
// "@" would otherwise bind an abstract socket, which has no file permissions.
func adminSocket(dataDir string) string {
	if abs, err := filepath.Abs(dataDir); err == nil {
		dataDir = abs
	}
	return filepath.Join(dataDir, "admin.sock")
}

// listen binds TCP addresses with net.Listen and the admin socket with
// listenAdmin.
func listen(network, address string) (net.Listener, error) {
	if network == "unix" {
		return listenAdmin(address)
	}
	return net.Listen(network, address)
}

// listenAdmin binds the admin socket readable only by the server's user.
// A lock file held for the server's lifetime makes it the socket's only
// owner, so a socket found while holding it was left by a stopped server
// and is replaced. A second server fails here, before touching the database.
func listenAdmin(path string) (net.Listener, error) {
	if !filepath.IsAbs(path) {
		return nil, fmt.Errorf("admin socket path %q must be absolute", path)
	}
	lock := flock.New(path + ".lock")
	locked, err := lock.TryLock()
	if err != nil {
		return nil, err
	}
	if !locked {
		return nil, fmt.Errorf("%s is in use: is another server running with this data directory?", path)
	}
	ln, err := bindAdmin(path)
	if err != nil {
		_ = lock.Unlock()
		return nil, err
	}
	return &lockedListener{Listener: ln, lock: lock}, nil
}

func bindAdmin(path string) (net.Listener, error) {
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

// lockedListener releases the admin lock after closing (and unlinking) the
// socket.
type lockedListener struct {
	net.Listener
	lock *flock.Flock
	once sync.Once
}

func (l *lockedListener) Close() error {
	err := l.Listener.Close()
	l.once.Do(func() { err = errors.Join(err, l.lock.Unlock()) })
	return err
}
