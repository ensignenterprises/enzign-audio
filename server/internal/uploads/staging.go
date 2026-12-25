package uploads

import (
	"errors"
	"io/fs"
	"os"
	"path"
	"strconv"
	"strings"
	"syscall"
)

// stagingDir holds partial uploads inside each library folder, so finishing
// one is a rename on the same filesystem. The scanner skips dot folders and
// non-audio extensions.
const stagingDir = ".enzign-uploads"

const (
	fileMode   = 0o644
	folderMode = 0o755
	// maxNameTries bounds the search for a free "Name (n).ext".
	maxNameTries = 1000
)

func partPath(id string) string { return stagingDir + "/" + id + ".part" }

// openRoot opens a library folder so later paths cannot leave it, even
// through symbolic links.
func openRoot(dir string) (*os.Root, error) {
	r, err := os.OpenRoot(dir)
	if err != nil {
		return nil, errRootUnavailable
	}
	return r, nil
}

// writeFailure turns a read-only or permission failure into errReadOnly.
func writeFailure(err error) error {
	if errors.Is(err, fs.ErrPermission) || errors.Is(err, syscall.EROFS) {
		return errReadOnly
	}
	return err
}

// createPart makes the staging folder and an empty part file.
func createPart(root *os.Root, id string) error {
	if err := root.MkdirAll(stagingDir, folderMode); err != nil {
		return writeFailure(err)
	}
	f, err := root.OpenFile(partPath(id), os.O_CREATE|os.O_EXCL|os.O_WRONLY, fileMode)
	if err != nil {
		return writeFailure(err)
	}
	return f.Close()
}

// sweepParts removes part files that no live upload owns, such as those
// left by a server restart.
func sweepParts(root *os.Root, live func(id string) bool) {
	dir, err := root.Open(stagingDir)
	if err != nil {
		return
	}
	defer func() { _ = dir.Close() }()
	entries, err := dir.ReadDir(-1)
	if err != nil {
		return
	}
	for _, e := range entries {
		id, ok := strings.CutSuffix(e.Name(), ".part")
		if ok && e.Type().IsRegular() && !live(id) {
			_ = root.Remove(stagingDir + "/" + e.Name())
		}
	}
}

// place moves the finished part file to folder/name without replacing an
// existing file. A taken name becomes "Name (2).ext" and so on. It returns
// the path used, relative to the root.
func place(root *os.Root, id string, folder []string, name string) (string, error) {
	dir := path.Join(folder...)
	if dir != "" {
		if err := root.MkdirAll(dir, folderMode); err != nil {
			return "", writeFailure(err)
		}
	}
	for n := 1; n <= maxNameTries; n++ {
		target := path.Join(dir, numbered(name, n))
		// Reserve the name first; the rename then replaces only our own empty file.
		f, err := root.OpenFile(target, os.O_CREATE|os.O_EXCL|os.O_WRONLY, fileMode)
		if errors.Is(err, fs.ErrExist) {
			continue
		}
		if err != nil {
			return "", writeFailure(err)
		}
		_ = f.Close()
		if err := root.Rename(partPath(id), target); err != nil {
			_ = root.Remove(target)
			return "", writeFailure(err)
		}
		return target, nil
	}
	return "", errNameTaken
}

// numbered is the name the nth file called name gets in one folder.
func numbered(name string, n int) string {
	if n == 1 {
		return name
	}
	ext := path.Ext(name)
	return strings.TrimSuffix(name, ext) + " (" + strconv.Itoa(n) + ")" + ext
}
