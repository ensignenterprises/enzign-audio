//go:build !unix

package library

import "io/fs"

func changeToken(fs.FileInfo) (string, int64) { return "", 0 }
