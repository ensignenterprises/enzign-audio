// Package probe reads audio metadata from local files using FFprobe.
package probe

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"time"
)

// Error classifies a probe failure without exposing library content.
type Error string

const (
	// ErrInvalidMedia means the input is corrupt or contains no audio FFprobe recognizes.
	ErrInvalidMedia Error = "input is not recognized audio or is corrupt"
	// ErrFFprobeMissing means the configured executable could not be found.
	ErrFFprobeMissing Error = "ffprobe executable not found"
)

func (e Error) Error() string { return string(e) }

// Prober runs FFprobe with a deadline on each invocation. An empty Path uses
// ffprobe on PATH, and a nonpositive Timeout uses 15 seconds.
type Prober struct {
	Path    string
	Timeout time.Duration
}

// Result holds the container and primary audio stream metadata. Unknown
// numeric values are zero. RawTags keeps the exact keys and values FFprobe
// reports at the format and stream levels, in that order for repeated keys.
type Result struct {
	Container  string
	Codec      string
	Duration   time.Duration
	Bitrate    int64 // Bits per second, from the primary stream when available.
	SampleRate int   // Hz.
	Channels   int
	Chapters   []Chapter
	HasCover   bool
	RawTags    map[string][]string
	Tags       Tags
}

// Chapter holds the start, end, and metadata of an embedded chapter.
type Chapter struct {
	Start   time.Duration
	End     time.Duration
	Title   string
	RawTags map[string]string
}

// Probe reads a regular local file. It honors the caller's cancellation and
// keeps FFprobe diagnostics out of errors because they can contain library data.
func (p Prober) Probe(ctx context.Context, path string) (Result, error) {
	if err := ctx.Err(); err != nil {
		return Result{}, err
	}
	absPath, err := filepath.Abs(path)
	if err != nil {
		return Result{}, errors.New("resolve audio input path")
	}
	info, err := os.Stat(absPath)
	if err != nil {
		var pathErr *os.PathError
		if errors.As(err, &pathErr) {
			return Result{}, fmt.Errorf("stat audio input: %w", pathErr.Err)
		}
		return Result{}, errors.New("stat audio input")
	}
	if !info.Mode().IsRegular() {
		return Result{}, ErrInvalidMedia
	}

	if p.Path == "" {
		p.Path = "ffprobe"
	}
	if p.Timeout <= 0 {
		p.Timeout = 15 * time.Second
	}
	ctx, cancel := context.WithTimeout(ctx, p.Timeout)
	defer cancel()

	// The whitelist also applies to nested inputs a demuxer may try to open.
	cmd := exec.CommandContext(ctx, p.Path, // #nosec G204 -- the executable is configured by the server operator.
		"-v", "error", "-protocol_whitelist", "file", "-of", "json",
		"-show_format", "-show_streams", "-show_chapters", "-i", absPath)
	cmd.Stderr = io.Discard
	data, err := cmd.Output()
	if ctx.Err() != nil {
		return Result{}, ctx.Err()
	}
	if errors.Is(err, exec.ErrNotFound) || errors.Is(err, os.ErrNotExist) {
		return Result{}, ErrFFprobeMissing
	}
	if err != nil {
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) && exitErr.ExitCode() == 1 {
			return Result{}, ErrInvalidMedia
		}
		return Result{}, fmt.Errorf("run ffprobe: %w", err)
	}
	return parse(data)
}
