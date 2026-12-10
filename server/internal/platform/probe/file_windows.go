//go:build !unix

package probe

import (
	"context"
	"errors"
	"os"
	"path/filepath"
)

// errInputChanged means the path no longer named the opened file.
var errInputChanged = errors.New("audio input changed while it was being read")

// probeFile probes the opened file by its path, because Windows has no
// seekable /dev/fd. It checks before and after that the path still names the
// same file, so a swapped path can't feed FFprobe a file from elsewhere
// unnoticed. Copying instead would cost a full read and temporary space for
// every changed file.
func (p Prober) probeFile(ctx context.Context, file *os.File) (Result, error) {
	path := file.Name()
	if !filepath.IsAbs(path) {
		return Result{}, errors.New("audio input must be opened by absolute path")
	}
	opened, err := file.Stat()
	if err != nil {
		return Result{}, pathError("stat audio input", err)
	}
	same := func() error {
		current, err := os.Stat(path)
		if err != nil {
			return pathError("stat audio input", err)
		}
		if !os.SameFile(opened, current) {
			return errInputChanged
		}
		return nil
	}
	if err := same(); err != nil {
		return Result{}, err
	}
	result, err := p.run(ctx, path, nil)
	if err != nil {
		return Result{}, err
	}
	if err := same(); err != nil {
		return Result{}, err
	}
	return result, nil
}
