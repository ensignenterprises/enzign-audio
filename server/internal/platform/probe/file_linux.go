package probe

import (
	"context"
	"os"
)

func (p Prober) probeFile(ctx context.Context, file *os.File) (Result, error) {
	return p.run(ctx, "/dev/fd/3", file)
}
