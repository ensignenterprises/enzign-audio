//go:build unix

package probe

import (
	"context"
	"os"
)

// probeFile hands FFprobe the already-open file as fd 3. Linux, macOS and
// the BSDs all expose it as a seekable /dev/fd/3, so the library path is
// never resolved again and nothing is copied.
func (p Prober) probeFile(ctx context.Context, file *os.File) (Result, error) {
	return p.run(ctx, "/dev/fd/3", file)
}
