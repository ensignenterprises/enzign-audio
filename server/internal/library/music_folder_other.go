//go:build !windows

package library

import (
	"os"
	"path/filepath"
)

func musicFolder() (string, error) {
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(home, "Music"), nil
}
