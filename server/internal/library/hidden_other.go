//go:build !windows

package library

import (
	"io/fs"
	"strings"
)

func isHidden(entry fs.DirEntry) (bool, error) {
	return strings.HasPrefix(entry.Name(), "."), nil
}
