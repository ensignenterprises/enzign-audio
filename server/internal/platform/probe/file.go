package probe

import (
	"context"
	"io"
	"os"
)

// probeFile gives FFprobe the open file itself, never its path, which could
// lead to another file by the time FFprobe opens it. Without a descriptor
// path the file is FFprobe's standard input, which it can seek in.
func (p Prober) probeFile(ctx context.Context, file *os.File, descriptor string) (Result, error) {
	if descriptor != "" {
		return p.run(ctx, []string{"-protocol_whitelist", "file"}, descriptor, nil, file)
	}
	// FFprobe shares the file's position, so it starts and ends at zero.
	if _, err := file.Seek(0, io.SeekStart); err != nil {
		return Result{}, pathError("read audio input", err)
	}
	result, probeErr := p.run(ctx, []string{"-protocol_whitelist", "fd", "-fd", "0"}, "fd:", file, nil)
	if _, err := file.Seek(0, io.SeekStart); err != nil {
		return Result{}, pathError("read audio input", err)
	}
	return result, probeErr
}
