package filecache

import (
	"crypto/rand"
	"os"
	"path/filepath"

	"golang.org/x/sys/windows"
)

// Vanishing creates a file in dir that is gone once it is closed, also after
// a crash. Windows can't remove the name of an open file, so it removes the
// file itself when the last handle closes.
func Vanishing(dir string) (*os.File, error) {
	return os.OpenFile(filepath.Join(dir, ".temporary-"+rand.Text()), // #nosec G304 -- a new name in the server's own folder.
		os.O_RDWR|os.O_CREATE|os.O_EXCL|windows.FILE_FLAG_DELETE_ON_CLOSE, 0o600)
}
