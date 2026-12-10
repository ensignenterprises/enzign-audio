// Package audioproc runs local audio tools with shared process controls.
package audioproc

import (
	"context"
	"io"
	"os"
	"os/exec"
	"runtime"
	"time"
)

// StandaloneFormats excludes playlist and other demuxers that can open
// independent files. The tool must also restrict its input protocols.
const StandaloneFormats = "aac,aiff,ape,asf,caf,flac,mov,mp4,m4a,mp3,ogg,wav,wv"

// Command uses an operator-configured executable and drops diagnostics that
// can contain library data. On Unix, cancellation kills the process group.
func Command(ctx context.Context, executable string, args ...string) *exec.Cmd {
	cmd := exec.CommandContext(ctx, executable, args...) // #nosec G204 -- configured by the server operator.
	cmd.Stderr = io.Discard
	configureKill(cmd)
	cmd.WaitDelay = 2 * time.Second
	return cmd
}

// DescriptorPath returns the seekable path for the first inherited extra
// file on platforms where that path is supported.
func DescriptorPath() string {
	if runtime.GOOS == "linux" || runtime.GOOS == "darwin" {
		if info, err := os.Stat("/dev/fd"); err == nil && info.IsDir() {
			return "/dev/fd/3"
		}
	}
	return ""
}
