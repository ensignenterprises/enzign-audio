package uploads

import (
	"bytes"
	"context"
	"errors"
	"io"
	"io/fs"
	"os"
	"path"
	"path/filepath"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// twin is a library file that an upload may be a second copy of. Each chunk
// is compared as it arrives, so finishing a large upload stays quick. While
// an upload has twins, the part file is empty and their bytes stand in for it.
type twin struct {
	path    string
	info    fs.FileInfo
	indexed bool
}

// findTwins lists the files of the upload's size that would make it a second
// copy: those with its name in its folder and, when the folder doesn't decide
// what the file belongs to, any other in the library folder.
func (s *Service) findTwins(ctx context.Context, dir *os.Root, r Root, folder string, req Request) ([]twin, error) {
	var twins []twin
	seen := map[string]bool{}
	add := func(p string, indexed bool) bool {
		info, err := dir.Lstat(filepath.FromSlash(p))
		if err == nil && info.Mode().IsRegular() && info.Size() == req.Size && !seen[p] {
			seen[p] = true
			twins = append(twins, twin{path: p, info: info, indexed: indexed})
		}
		return err == nil
	}
	// The parts of a spoken book are the files of one folder. Two books can
	// share a part, such as a publisher's jingle, and each needs its own.
	if r.Kind == config.Music || strings.EqualFold(path.Ext(req.FileName), ".m4b") {
		files, err := s.library.FilesOfSize(ctx, r.ID, req.Size)
		if err != nil {
			return nil, err
		}
		for _, p := range files {
			add(p, true)
		}
	}
	for n := 1; n <= maxNameTries && add(path.Join(folder, numbered(req.FileName, n)), false); n++ {
	}
	return twins, nil
}

// appendTwin takes the next chunk while library files equal everything before
// it. As long as one does, its bytes stand in for the part file, so sending a
// song again writes nothing. It returns the files that still match.
func appendTwin(u *upload, body io.Reader) (int64, []twin, error) {
	remaining := u.Size - u.Offset
	var chunk bytes.Buffer
	chunk.Grow(int(min(remaining, ChunkBytes)) + bytes.MinRead)
	n, readErr := chunk.ReadFrom(io.LimitReader(body, remaining+1))
	if n > remaining {
		return 0, u.twins, errTooMuch
	}
	if readErr != nil {
		readErr = errors.Join(errChunk, readErr)
	}
	dir, err := openRoot(u.rootDir)
	if err != nil {
		return 0, u.twins, err
	}
	defer func() { _ = dir.Close() }()
	var same []twin
	for _, t := range u.twins {
		if t.holds(dir, chunk.Bytes(), u.Offset) {
			same = append(same, t)
		}
	}
	if len(same) > 0 {
		return n, same, readErr
	}
	// It is another file after all, so the part file needs what came before.
	if err := copyStart(dir, u); err != nil {
		return 0, nil, err
	}
	written, err := appendPart(u, &chunk)
	return written, nil, errors.Join(err, readErr)
}

// holds reports whether the file has these bytes at offset.
func (t twin) holds(dir *os.Root, want []byte, offset int64) bool {
	f, err := dir.Open(filepath.FromSlash(t.path))
	if err != nil {
		return false
	}
	defer func() { _ = f.Close() }()
	got := make([]byte, min(len(want), 256<<10))
	for len(want) > 0 {
		part := got[:min(len(want), len(got))]
		if _, err := f.ReadAt(part, offset); err != nil || !bytes.Equal(part, want[:len(part)]) {
			return false
		}
		want, offset = want[len(part):], offset+int64(len(part))
	}
	return true
}

// unchanged reports whether nobody touched the file since the upload began.
func (t twin) unchanged(dir *os.Root) bool {
	now, err := dir.Lstat(filepath.FromSlash(t.path))
	return err == nil && os.SameFile(t.info, now) && now.Size() == t.info.Size() && now.ModTime().Equal(t.info.ModTime())
}

// copyStart writes the bytes before the upload's offset, which equal the
// first twin's, to the part file.
func copyStart(dir *os.Root, u *upload) error {
	if u.Offset == 0 {
		return nil
	}
	from, err := dir.Open(filepath.FromSlash(u.twins[0].path))
	if err != nil {
		return errTwinChanged
	}
	defer func() { _ = from.Close() }()
	part, err := dir.OpenFile(partPath(u.ID), os.O_WRONLY|os.O_TRUNC, fileMode)
	if err != nil {
		return errNotFound
	}
	defer func() { _ = part.Close() }()
	if n, err := io.Copy(part, io.LimitReader(from, u.Offset)); err != nil || n != u.Offset {
		return errors.Join(errTwinChanged, writeFailure(err))
	}
	if !u.twins[0].unchanged(dir) {
		return errTwinChanged
	}
	return nil
}

// unchangedTwin returns a file equal to the whole upload that nobody touched
// since the upload began.
func unchangedTwin(u *upload) (twin, bool) {
	dir, err := openRoot(u.rootDir)
	if err != nil {
		return twin{}, false
	}
	defer func() { _ = dir.Close() }()
	for _, t := range u.twins {
		if t.unchanged(dir) {
			return t, true
		}
	}
	return twin{}, false
}
