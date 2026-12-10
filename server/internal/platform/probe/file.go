package probe

import (
	"context"
	"errors"
	"os"
	"path/filepath"
)

// errInputChanged means the path no longer named the opened file.
var errInputChanged = errors.New("audio input changed while it was being read")

func (p Prober) probeFile(ctx context.Context, file *os.File, descriptor string) (Result, error) {
	if descriptor != "" {
		return p.run(ctx, descriptor, file)
	}
	// Path probing checks for replacements on either side of FFprobe. A
	// temporary replacement that is restored between the checks can evade them.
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
	result, probeErr := p.run(ctx, path, nil)
	if err := same(); err != nil {
		return Result{}, err
	}
	return result, probeErr
}
