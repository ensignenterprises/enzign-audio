//go:build !windows

package filecache

import (
	"errors"
	"os"
)

// Vanishing creates a file in dir that is gone once it is closed, also after
// a crash. It never has a name that another program could open.
func Vanishing(dir string) (*os.File, error) {
	f, err := os.CreateTemp(dir, ".temporary-*")
	if err != nil {
		return nil, err
	}
	if err := os.Remove(f.Name()); err != nil {
		return nil, errors.Join(err, f.Close(), os.Remove(f.Name()))
	}
	return f, nil
}
