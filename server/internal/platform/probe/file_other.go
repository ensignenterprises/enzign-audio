//go:build !linux

package probe

import (
	"context"
	"io"
	"os"
)

func (p Prober) probeFile(ctx context.Context, file *os.File) (Result, error) {
	// Keep the input seekable and avoid resolving the library path a second
	// time on platforms without Linux's seekable /dev/fd interface.
	copyFile, err := os.CreateTemp("", "enzign-audio-probe-*")
	if err != nil {
		return Result{}, pathError("create temporary audio input", err)
	}
	defer func() { _ = os.Remove(copyFile.Name()) }()
	defer func() { _ = copyFile.Close() }()
	info, err := file.Stat()
	if err != nil {
		return Result{}, pathError("stat audio input", err)
	}
	if _, err := io.Copy(copyFile, cancelableReader{ctx, io.NewSectionReader(file, 0, info.Size())}); err != nil {
		if ctx.Err() != nil {
			return Result{}, ctx.Err()
		}
		return Result{}, pathError("copy audio input", err)
	}
	if err := copyFile.Close(); err != nil {
		return Result{}, pathError("close temporary audio input", err)
	}
	return p.run(ctx, copyFile.Name(), nil)
}

type cancelableReader struct {
	ctx context.Context
	r   io.Reader
}

func (r cancelableReader) Read(p []byte) (int, error) {
	if err := r.ctx.Err(); err != nil {
		return 0, err
	}
	return r.r.Read(p)
}
