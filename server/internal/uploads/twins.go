package uploads

import (
	"bytes"
	"context"
	"io"
	"io/fs"
	"os"
	"path"
	"path/filepath"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// twin is a library file that an upload may be a second copy of. Each chunk
// is compared as it arrives, so finishing a large upload stays quick.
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

// sameSoFar returns the twins that also match the n bytes just written at
// the upload's offset.
func sameSoFar(u *upload, n int64) []twin {
	if len(u.twins) == 0 || n == 0 {
		return u.twins
	}
	dir, err := openRoot(u.rootDir)
	if err != nil {
		return nil
	}
	defer func() { _ = dir.Close() }()
	part, err := dir.Open(partPath(u.ID))
	if err != nil {
		return nil
	}
	defer func() { _ = part.Close() }()
	var same []twin
	for _, t := range u.twins {
		f, err := dir.Open(filepath.FromSlash(t.path))
		if err != nil {
			continue
		}
		if sameBytes(io.NewSectionReader(part, u.Offset, n), io.NewSectionReader(f, u.Offset, n)) {
			same = append(same, t)
		}
		_ = f.Close()
	}
	return same
}

// sameBytes reports whether two readers of equal length hold the same bytes.
func sameBytes(a, b *io.SectionReader) bool {
	x, y := make([]byte, 64<<10), make([]byte, 64<<10)
	for left := a.Size(); left > 0; {
		n := min(left, int64(len(x)))
		if _, err := io.ReadFull(a, x[:n]); err != nil {
			return false
		}
		if _, err := io.ReadFull(b, y[:n]); err != nil {
			return false
		}
		if !bytes.Equal(x[:n], y[:n]) {
			return false
		}
		left -= n
	}
	return true
}

// unchangedTwin returns a file equal to the whole upload that nobody touched
// since the comparison began.
func unchangedTwin(u *upload) (twin, bool) {
	if len(u.twins) == 0 {
		return twin{}, false
	}
	dir, err := openRoot(u.rootDir)
	if err != nil {
		return twin{}, false
	}
	defer func() { _ = dir.Close() }()
	for _, t := range u.twins {
		now, err := dir.Lstat(filepath.FromSlash(t.path))
		if err == nil && os.SameFile(t.info, now) && now.Size() == t.info.Size() && now.ModTime().Equal(t.info.ModTime()) {
			return t, true
		}
	}
	return twin{}, false
}
