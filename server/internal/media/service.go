// Package media serves cataloged audio directly or as a live transcode.
package media

import (
	"context"
	"os"
	"strings"
	"time"
)

// Error classifies stream setup failures without exposing library data.
type Error string

func (e Error) Error() string { return string(e) }

const (
	// ErrNotFound means the track is unavailable.
	ErrNotFound Error = "Track is unavailable"
	// ErrChanged means the catalog needs to be refreshed before playback.
	ErrChanged       Error = "Track has changed. Rescan the library before playing it."
	errNotAcceptable Error = "The track cannot be served in any requested format"
	errFFmpegMissing Error = "FFmpeg is unavailable"
	errBusy          Error = "All transcoders are busy. Try again shortly."
	errTranscode     Error = "FFmpeg could not transcode the track"
)

const transcodeFormat = "mp4:aac"
const transcodeType = "audio/mp4"
const transcodeLimit = 2

// Source is an already-open, verified file. Stamp describes its cataloged
// version and contains no path, title or tags.
type Source struct {
	File             *os.File
	Container, Codec string
	AudioStream      int
	Stamp            string
	Modified         time.Time
}

// TrackOpener resolves opaque track IDs to cataloged files.
type TrackOpener interface {
	OpenTrack(context.Context, string) (Source, error)
}

// Service selects representations and limits concurrent transcoding.
type Service struct {
	tracks TrackOpener
	ffmpeg string
	slots  chan struct{}
}

// New constructs the media service with a limit of two live transcodes.
func New(tracks TrackOpener, ffmpeg string) *Service {
	if ffmpeg == "" {
		ffmpeg = "ffmpeg"
	}
	return &Service{tracks: tracks, ffmpeg: ffmpeg, slots: make(chan struct{}, transcodeLimit)}
}

func representation(source Source, formats *string) (contentType string, transcode bool, err error) {
	container, contentType := mediaFormat(source.Container)
	if formats == nil {
		return contentType, false, nil
	}
	wantTranscode := false
	for format := range strings.SplitSeq(*formats, ",") {
		switch strings.ToLower(strings.TrimSpace(format)) {
		case container + ":" + source.Codec:
			return contentType, false, nil
		case transcodeFormat:
			wantTranscode = true
		}
	}
	if wantTranscode {
		return transcodeType, true, nil
	}
	return "", false, errNotAcceptable
}

func mediaFormat(detected string) (container, contentType string) {
	// FFprobe reports all the aliases of a demuxer, e.g. mov,mp4,m4a,…
	first, _, _ := strings.Cut(detected, ",")
	switch first {
	case "mov", "mp4", "m4a":
		return "mp4", "audio/mp4"
	case "mp3":
		return "mp3", "audio/mpeg"
	case "aac", "flac", "ogg", "wav":
		return first, "audio/" + first
	case "aiff", "ape", "caf":
		return first, "audio/x-" + first
	case "wv":
		return first, "audio/x-wavpack"
	case "asf":
		return first, "audio/x-ms-wma"
	default:
		return first, "application/octet-stream"
	}
}
