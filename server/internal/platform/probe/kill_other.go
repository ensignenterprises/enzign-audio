//go:build !unix

package probe

import "os/exec"

// configureKill keeps the default cancellation, which kills only FFprobe
// itself. Probe's WaitDelay still bounds the wait for its output.
func configureKill(*exec.Cmd) {}
