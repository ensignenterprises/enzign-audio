// Package privatedir makes the folder that holds the server's secrets.
package privatedir

import (
	"errors"
	"io"
	"os"
)

// Make creates a folder that only this user can open. On Windows that also
// covers administrators and the system, and everything later made inside. An
// existing folder is made private only while it is empty: one with other
// files in it may be shared on purpose.
func Make(path string) error {
	if err := os.MkdirAll(path, 0o700); err != nil {
		return err
	}
	dir, err := os.Open(path) //nolint:gosec // the configured data directory
	if err != nil {
		return err
	}
	_, err = dir.Readdirnames(1)
	if closeErr := dir.Close(); closeErr != nil {
		return closeErr
	}
	if errors.Is(err, io.EOF) {
		return restrict(path)
	}
	return err
}
