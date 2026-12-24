package library

import (
	"context"
	"crypto/sha256"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/filecache"
)

const maxCoverBytes = 12 << 20

type coverSource struct {
	id       string
	embedded bool
}

func (s store) coverSource(ctx context.Context, kind apigen.GetLibraryCoverParamsKind, id string) (coverSource, error) {
	track, embedded, err := s.browse().CoverSource(ctx, kind, id)
	return coverSource{id: track, embedded: embedded}, err
}

// coverService finds a cover, and keeps its thumbnails so that the original is
// read only once.
type coverService struct {
	catalog *Service
	ffmpeg  string
	slots   chan struct{}
	cache   *filecache.Cache
}

// cover is one thumbnail. Its tag changes with the picture and the size.
type cover struct {
	tag  string
	data []byte // nil when the client already has it
}

// thumbnail returns the cover at size, or only its tag if known matches it.
func (s *coverService) thumbnail(ctx context.Context, kind apigen.GetLibraryCoverParamsKind, id string, size int, known func(tag string) bool) (cover, error) {
	source, err := s.catalog.store.coverSource(ctx, kind, id)
	if err != nil {
		return cover{}, err
	}
	audio, err := s.catalog.OpenTrack(ctx, source.id)
	if err != nil {
		return cover{}, errNotFound
	}
	defer func() { _ = audio.File.Close() }()
	if source.embedded {
		found, err := s.prepare(ctx, "embedded:"+source.id+":"+audio.Stamp, size, known, func() []byte {
			data := s.embedded(ctx, audio.File.OSFile())
			if !audio.File.Unchanged() {
				return nil
			}
			return data
		})
		if err != nil || found.tag != "" {
			return found, err
		}
	}
	track, err := s.catalog.store.playbackTrack(ctx, source.id)
	if err != nil || !audio.File.Unchanged() || ctx.Err() != nil {
		return cover{}, errNotFound
	}
	return s.sidecar(ctx, track, size, known)
}

// prepare returns the picture that version names, reading it with load the
// first time. The result has no tag if there is no usable picture.
func (s *coverService) prepare(ctx context.Context, version string, size int, known func(string) bool, load func() []byte) (cover, error) {
	key := coverKey(version, size)
	stored := func() (cover, bool) {
		if known(key) {
			return cover{tag: key}, true
		}
		data, ok := s.cache.Get(key)
		return cover{key, data}, ok
	}
	if found, ok := stored(); ok {
		return found, nil
	}
	select {
	case s.slots <- struct{}{}:
		defer func() { <-s.slots }()
	case <-ctx.Done():
		return cover{}, ctx.Err()
	}
	// Another request may have prepared it while this one waited.
	if found, ok := stored(); ok {
		return found, nil
	}
	var result cover
	for edge, data := range thumbnails(load()) {
		s.cache.Put(coverKey(version, edge), data)
		if edge == size {
			result = cover{key, data}
		}
	}
	return result, nil
}

// coverKey names a thumbnail without telling what it shows. Change the number
// when thumbnails are made differently.
func coverKey(version string, size int) string {
	return fmt.Sprintf("%x", sha256.Sum256(fmt.Appendf(nil, "1:%d:%s", size, version)))
}

func (s *coverService) sidecar(ctx context.Context, track playbackTrack, size int, known func(string) bool) (cover, error) {
	var root rootScan
	root.Path = track.root
	if err := root.open(); err != nil {
		return cover{}, errNotFound
	}
	defer func() { _ = root.dir.Close() }()
	dir := filepath.Dir(filepath.FromSlash(track.path))
	for _, stem := range []string{"cover", "Cover", "folder", "Folder", "front", "Front"} {
		for _, ext := range []string{".jpg", ".jpeg", ".png", ".JPG", ".JPEG", ".PNG"} {
			path := filepath.Join(dir, stem+ext)
			info, err := root.dir.Lstat(path)
			if err != nil || !info.Mode().IsRegular() || info.Size() > maxCoverBytes {
				continue
			}
			version := fmt.Sprintf("sidecar:%s:%s:%v", track.root, path, stampFile(info))
			found, err := s.prepare(ctx, version, size, known, func() []byte { return sidecarImage(root.dir, path, info) })
			if err != nil {
				return cover{}, err
			}
			if found.tag != "" && root.sameRoot() {
				return found, nil
			}
		}
	}
	return cover{}, errNotFound
}

// sidecarImage reads the file that before describes, or nothing if it changes.
func sidecarImage(root *os.Root, path string, before fs.FileInfo) []byte {
	file, err := openAudio(root, path)
	if err != nil {
		return nil
	}
	defer func() { _ = file.Close() }()
	info, err := file.Stat()
	if err != nil || !sameFile(before, info) {
		return nil
	}
	data, err := io.ReadAll(io.LimitReader(file, maxCoverBytes+1))
	if err != nil {
		return nil
	}
	after, err := file.Stat()
	if err != nil || !sameFile(before, after) {
		return nil
	}
	return data
}

// coverReader is a prober that reads embedded pictures itself, as in the apps.
type coverReader interface {
	Cover(context.Context, *os.File) []byte
}

func (s *coverService) embedded(ctx context.Context, file *os.File) []byte {
	if reader, ok := s.catalog.prober.(coverReader); ok {
		return reader.Cover(ctx, file)
	}
	return s.extract(ctx, file)
}

// extract copies only the picture packet. The verified audio handle stays
// seekable for containers with a trailing index. Never give FFmpeg a library
// pathname.
func (s *coverService) extract(ctx context.Context, file *os.File) []byte {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	path := audioproc.DescriptorPath()
	args := []string{"-nostdin", "-v", "error", "-format_whitelist", audioproc.StandaloneFormats}
	if path == "" {
		args = append(args, "-protocol_whitelist", "fd", "-fd", "0", "-i", "fd:")
	} else {
		args = append(args, "-protocol_whitelist", "file", "-i", path)
	}
	args = append(args, "-map", "0:v:0", "-frames:v", "1", "-c:v", "copy", "-f", "image2pipe", "pipe:1")
	cmd := audioproc.Command(ctx, s.ffmpeg, args...)
	if path == "" {
		cmd.Stdin = file
	} else {
		cmd.ExtraFiles = []*os.File{file}
	}
	out, err := cmd.StdoutPipe()
	if err != nil || cmd.Start() != nil {
		return nil
	}
	data, readErr := io.ReadAll(io.LimitReader(out, maxCoverBytes+1))
	if readErr != nil || len(data) > maxCoverBytes {
		cancel()
	}
	if err := cmd.Wait(); err != nil || readErr != nil {
		return nil
	}
	return data
}
