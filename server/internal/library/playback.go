package library

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"time"
)

const (
	// ErrPlaybackNotFound means no playable file is available for that ID.
	ErrPlaybackNotFound serviceError = "Track is unavailable"
	// ErrPlaybackChanged means the catalog no longer describes the file.
	ErrPlaybackChanged serviceError = "Track has changed. Rescan the library before playing it."
)

type playbackTrack struct {
	root, path, codec, container, identity string
	audioStream                            int
	fileStamp
}

// PlaybackFile holds an open cataloged file and its format and version.
type PlaybackFile struct {
	File             *os.File
	Container, Codec string
	AudioStream      int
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
	if !track.matches(file, current) || !r.sameRoot() {
		_ = file.Close()
		return PlaybackFile{}, ErrPlaybackChanged
	}
	return PlaybackFile{
		File: file, Container: track.container, Codec: track.codec, AudioStream: track.audioStream,
		Stamp:    fmt.Sprintf("%d:%d:%d:%s", track.size, track.mtime, track.ctime, track.identity),
		Modified: time.Unix(0, track.mtime),
	}, nil
}

func (t playbackTrack) matches(file *os.File, current fs.FileInfo) bool {
	opened, err := file.Stat()
	if err != nil || !sameFile(current, opened) {
		return false
	}
	identity, err := fileIdentity(file, opened)
	return err == nil && identity == t.identity
}

func playbackOpenError(err error) error {
	if errors.Is(err, fs.ErrNotExist) || errors.Is(err, fs.ErrPermission) {
		return ErrPlaybackNotFound
	}
	return ErrPlaybackChanged
}
