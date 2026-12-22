package library

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"sync/atomic"
	"time"
)

const (
	// ErrPlaybackNotFound means no playable file is available for that ID.
	ErrPlaybackNotFound serviceError = "Track is unavailable"
	// ErrPlaybackChanged means the catalog no longer describes the file.
	ErrPlaybackChanged serviceError = "Track has changed. Rescan the library before playing it."
)

type playbackTrack struct {
	root, path, codec, container, brand, identity string
	audioStream                                   int
	durationMs                                    int64
	fileStamp
}

// PlaybackFile holds an open cataloged file and its format and version.
type PlaybackFile struct {
	File             *PlaybackReader
	Container, Codec string
	Brand            string
	AudioStream      int
	Duration         time.Duration
	Size             int64
	Stamp            string
	Modified         time.Time
}

// OpenTrack opens the cataloged file by opaque ID. The caller owns its handle.
func (s *Service) OpenTrack(ctx context.Context, id string) (PlaybackFile, error) {
	track, err := s.store.playbackTrack(ctx, id)
	if err != nil {
		return PlaybackFile{}, err
	}
	if track.identity == "" || track.container == "" {
		return PlaybackFile{}, ErrPlaybackChanged
	}
	var r rootScan
	r.Path = track.root
	if err := r.open(); err != nil {
		return PlaybackFile{}, playbackOpenError(err)
	}
	defer func() { _ = r.dir.Close() }()

	path := filepath.FromSlash(track.path)
	current, err := r.dir.Lstat(path)
	if err != nil {
		return PlaybackFile{}, playbackOpenError(err)
	}
	if !current.Mode().IsRegular() || stampFile(current) != track.fileStamp {
		return PlaybackFile{}, ErrPlaybackChanged
	}
	file, err := openAudio(r.dir, path)
	if err != nil {
		return PlaybackFile{}, playbackOpenError(err)
	}
	reader := &PlaybackReader{file: file, stamp: track.fileStamp, identity: track.identity}
	if !reader.Unchanged() || !r.sameRoot() {
		_ = file.Close()
		return PlaybackFile{}, ErrPlaybackChanged
	}
	return PlaybackFile{
		File: reader, Container: track.container, Codec: track.codec, Brand: track.brand,
		AudioStream: track.audioStream, Duration: time.Duration(track.durationMs) * time.Millisecond, Size: track.size,
		Stamp:    fmt.Sprintf("%d:%d:%d:%s", track.size, track.mtime, track.ctime, track.identity),
		Modified: time.Unix(0, track.mtime),
	}, nil
}

// PlaybackReader checks the verified open handle before and after reading.
type PlaybackReader struct {
	file     *os.File
	stamp    fileStamp
	identity string
	changed  atomic.Bool
}

// Unchanged reports whether the open handle still matches the catalog.
func (f *PlaybackReader) Unchanged() bool {
	if f.changed.Load() {
		return false
	}
	info, err := f.file.Stat()
	if err != nil || !info.Mode().IsRegular() || stampFile(info) != f.stamp {
		f.changed.Store(true)
		return false
	}
	identity, err := fileIdentity(f.file, info)
	if err != nil || identity != f.identity {
		f.changed.Store(true)
		return false
	}
	return !f.changed.Load()
}

// Read discards any bytes read concurrently with an in-place edit.
func (f *PlaybackReader) Read(p []byte) (int, error) {
	if !f.Unchanged() {
		return 0, ErrPlaybackChanged
	}
	n, err := f.file.Read(p)
	if !f.Unchanged() {
		return 0, ErrPlaybackChanged
	}
	return n, err
}

// Seek moves the read offset of the open handle.
func (f *PlaybackReader) Seek(offset int64, whence int) (int64, error) {
	return f.file.Seek(offset, whence)
}

// OSFile is the verified open handle, for a child process such as FFmpeg
// to read directly. Callers must keep checking Unchanged while it reads.
func (f *PlaybackReader) OSFile() *os.File { return f.file }

// Close releases the open handle.
func (f *PlaybackReader) Close() error { return f.file.Close() }

func playbackOpenError(err error) error {
	if errors.Is(err, fs.ErrNotExist) || errors.Is(err, fs.ErrPermission) {
		return ErrPlaybackNotFound
	}
	return ErrPlaybackChanged
}
