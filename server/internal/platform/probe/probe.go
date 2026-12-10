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

// waitDelay bounds how long Probe waits for output after cancellation.
const waitDelay = 2 * time.Second

// Check verifies FFprobe can run before a scan starts reading or updating its catalog.
func (p Prober) Check(ctx context.Context) error {
	timeout := 2 * time.Second
	if p.Timeout > 0 {
		timeout = min(timeout, p.Timeout)
	}
	ctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	return commandError(ctx, p.command(ctx, "-version").Run())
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
	if err := checkReadable(absPath); err != nil {
		return Result{}, err
	}
	return p.run(ctx, absPath, nil)
}

// ProbeFile reads metadata from an already-open regular file. The caller owns f.
func (p Prober) ProbeFile(ctx context.Context, f *os.File) (Result, error) {
	if err := ctx.Err(); err != nil {
		return Result{}, err
	}
	return p.probeFile(ctx, f, descriptorPath())
}

func (p Prober) run(ctx context.Context, input string, file *os.File) (Result, error) {
	if p.Timeout <= 0 {
		p.Timeout = 15 * time.Second
	}
	ctx, cancel := context.WithTimeout(ctx, p.Timeout)
	defer cancel()

	// The whitelist also applies to nested inputs a demuxer may try to open.
	args := []string{
		"-v", "error", "-protocol_whitelist", "file", "-of", "json",
		// Accept standalone audio containers, excluding demuxers that load
		// playlists or references to other files.
		"-format_whitelist", "aac,aiff,ape,asf,caf,flac,mov,mp4,m4a,mp3,ogg,wav,wv",
		"-show_format", "-show_streams", "-show_chapters", "-i", input,
	}
	cmd := p.command(ctx, args...)
	if file != nil {
		cmd.ExtraFiles = []*os.File{file}
	}
	data, err := cmd.Output()
	if err := commandError(ctx, err); err != nil {
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) && exitErr.ExitCode() == 1 {
			return Result{}, ErrInvalidMedia
		}
		return Result{}, err
	}
	return parse(data)
}

func (p Prober) command(ctx context.Context, args ...string) *exec.Cmd {
	if p.Path == "" {
		p.Path = "ffprobe"
	}
	cmd := exec.CommandContext(ctx, p.Path, args...) // #nosec G204 -- the executable is configured by the server operator.
	cmd.Stderr = io.Discard
	// A wrapper script can leave FFprobe running after the wrapper is killed.
	// Kill the whole process group, and stop waiting on its output soon after.
	configureKill(cmd)
	cmd.WaitDelay = waitDelay
	return cmd
}

func commandError(ctx context.Context, err error) error {
	if ctxErr := ctx.Err(); ctxErr != nil {
		return ctxErr
	}
	if errors.Is(err, exec.ErrNotFound) || errors.Is(err, os.ErrNotExist) {
		return ErrFFprobeMissing
	}
	if err != nil {
		return fmt.Errorf("run ffprobe: %w", err)
	}
	return nil
}

// checkReadable reports permission and missing-file problems as such,
// instead of as invalid media after FFprobe fails. It checks the file type
// before opening, because opening a named pipe would block.
func checkReadable(path string) error {
	info, err := os.Stat(path)
	if err != nil {
		return pathError("stat audio input", err)
	}
	if !info.Mode().IsRegular() {
		return ErrInvalidMedia
	}
	f, err := os.Open(path) // #nosec G304 -- library paths come from configured folders.
	if err != nil {
		return pathError("open audio input", err)
	}
	return f.Close()
}

// pathError keeps the cause of a file error but drops the path, which is
// library content.
func pathError(op string, err error) error {
	var pe *os.PathError
	if errors.As(err, &pe) {
		return fmt.Errorf("%s: %w", op, pe.Err)
	}
	return errors.New(op)
}
