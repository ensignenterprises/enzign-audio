// Package privatedir makes the folder that holds the server's secrets.
package privatedir

import (
	"errors"
	"io"
	"io/fs"
	"os"
	"path/filepath"
)

// Make creates a folder that only this user can open. On Windows that also
// covers administrators and the system, and everything later made inside. An
// existing folder is made private only while it is empty: one with other
// files in it may be shared on purpose.
func Make(path string) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	// It is private from the start, so nobody can put a file in it first.
	if err := create(path); !errors.Is(err, fs.ErrExist) {
		return err
	}
	if empty, err := isEmpty(path); err != nil || !empty {
		return err
	}
	if err := restrict(path); err != nil {
		return err
	}
	if empty, err := isEmpty(path); err != nil || empty {
		return err
	}
	return errors.New("someone put a file in the empty folder while it was made private; choose another folder")
}

func isEmpty(path string) (bool, error) {
	dir, err := os.Open(path) //nolint:gosec // the configured data directory
	if err != nil {
		return false, err
	}
	_, err = dir.Readdirnames(1)
	if closeErr := dir.Close(); closeErr != nil {
		return false, closeErr
	}
	if errors.Is(err, io.EOF) {
		return true, nil
	}
	return false, err
}
