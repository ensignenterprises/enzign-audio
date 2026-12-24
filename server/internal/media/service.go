// Package media serves cataloged audio directly or as a live transcode.
package media

import (
	"context"
	"io"
	"strings"
	"time"
)

// Error classifies stream setup failures without exposing library data.
type Error string

func (e Error) Error() string { return string(e) }

const (
	errNoAnalysis Error = "This library can't analyze audio"
	// ErrNotFound means the track is unavailable.
	ErrNotFound Error = "Track is unavailable"
	// ErrChanged means the catalog needs to be refreshed before playback.
	ErrChanged       Error = "Track has changed. Rescan the library before playing it."
	errNotAcceptable Error = "The track cannot be served in any requested format"
	errFFmpegMissing Error = "FFmpeg is unavailable"
	errBusy          Error = "All transcoders are busy. Try again shortly."
	errTranscode     Error = "FFmpeg could not transcode the track"
	// A live transcode has no length, and HTTP/1.0 can only end it by closing
	// the connection, which a client can't tell apart from completion.
	errNeedsHTTP11 Error = "Transcoding needs HTTP/1.1 or newer"
)

const transcodeFormat = "mp4:aac"
const transcodeType = "audio/mp4"
const transcodeLimit = 2

// A stalled conversion gives its encoder to someone else.
const streamWriteTimeout = 30 * time.Second

// Players stop reading once they are far enough ahead: when paused, or with
// the next track prepared early. A file being read holds no encoder, so its
// stream can wait. Dropping it would interrupt playback later.
const streamPauseTimeout = 30 * time.Minute

// Source is an already-open, verified file. Stamp describes its cataloged
// version and contains no path, title or tags.
type Source struct {
	File             VerifiedFile
	Container, Codec string
	Brand            string
	AudioStream      int
	Duration         time.Duration
	Size             int64
	Stamp            string
	Tag              string // the ETag, if it isn't made from the stamp
	Modified         time.Time
}

// VerifiedFile guards reads and exposes the same verification between reads.
type VerifiedFile interface {
	io.ReadSeekCloser
	Unchanged() bool
}

// TrackOpener resolves opaque track IDs to cataloged files.
type TrackOpener interface {
	OpenTrack(context.Context, string) (Source, error)
}

// Service selects representations and limits concurrent transcoding.
type Service struct {
	cache         *audioCache
	high          *highCopies
	voice         *voiceService
	tracks        TrackOpener
	ffmpeg        string
	slots         chan struct{}
	waveformSlots chan struct{}
	writeTimeout  time.Duration
	pauseTimeout  time.Duration
}

// New constructs the media service with a limit of two live transcodes.
func New(tracks TrackOpener, ffmpeg string) *Service {
	if ffmpeg == "" {
		ffmpeg = "ffmpeg"
	}
	return &Service{
		tracks: tracks, ffmpeg: ffmpeg, slots: make(chan struct{}, transcodeLimit),
		waveformSlots: make(chan struct{}, 1),
		writeTimeout:  streamWriteTimeout,
		pauseTimeout:  streamPauseTimeout,
	}
}

// NewDirect serves only originals, for the library inside an app. The import
// has already checked that the device plays them (see Plays).
func NewDirect(tracks TrackOpener) *Service {
	return &Service{tracks: tracks, writeTimeout: streamWriteTimeout, pauseTimeout: streamPauseTimeout}
}

func (s *Service) direct() bool { return s.ffmpeg == "" }

// Plays reports whether formats, a list of container:codec pairs, names a
// probed file's own format.
func Plays(detected, brand, codec, formats string) bool {
	_, transcode, err := representation(Source{Container: detected, Brand: directBrand(brand), Codec: codec}, &formats)
	return err == nil && !transcode
}

// directBrand treats every MP4 brand but QuickTime's as plain MP4. A server
// can fall back to converting a rare one, such as a phone recorder's 3gp4.
// Here the codec decides, since players open them all.
func directBrand(brand string) string {
	if brand == "qt  " {
		return brand
	}
	return "isom"
}

func representation(source Source, formats *string) (contentType string, transcode bool, err error) {
	container, contentType := mediaFormat(source.Container, source.Brand)
	if formats == nil {
		return contentType, false, nil
	}
	wantTranscode := false
	for format := range strings.SplitSeq(*formats, ",") {
		switch strings.ToLower(strings.TrimSpace(format)) {
		case container + ":" + source.Codec:
			if container != "" {
				return contentType, false, nil
			}
		case transcodeFormat:
			wantTranscode = true
		}
	}
	if wantTranscode {
		return transcodeType, true, nil
	}
	return "", false, errNotAcceptable
}

func mediaFormat(detected, brand string) (container, contentType string) {
	// FFprobe reports all the aliases of a demuxer, e.g. mov,mp4,m4a,…
	first, _, _ := strings.Cut(detected, ",")
	switch first {
	case "mov", "mp4", "m4a":
		switch brand {
		case "M4A ", "M4B ", "mp41", "mp42", "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "iso7", "iso8", "iso9":
			return "mp4", "audio/mp4"
		case "qt  ":
			return "mov", "video/quicktime"
		default:
			return "", "application/octet-stream"
		}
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
