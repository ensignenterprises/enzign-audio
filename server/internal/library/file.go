package library

import (
	"io/fs"
	"os"
)

func stampFile(info fs.FileInfo) fileStamp {
	identity, ctime := changeToken(info)
	return fileStamp{size: info.Size(), mtime: info.ModTime().UnixNano(), ctime: ctime, identity: identity}
}

func sameFile(before, after fs.FileInfo) bool {
	return after.Mode().IsRegular() && os.SameFile(before, after) && stampFile(before) == stampFile(after)
}
