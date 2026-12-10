//go:build !unix && !windows

package library

import (
	"io/fs"
	"os"
)

func fileIdentity(*os.File, fs.FileInfo) (string, error) { return "", nil }
