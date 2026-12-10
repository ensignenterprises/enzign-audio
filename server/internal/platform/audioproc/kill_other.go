//go:build !unix

package audioproc

import "os/exec"

// configureKill keeps the default cancellation, which kills only the child
// itself. WaitDelay still bounds the wait for its output.
func configureKill(*exec.Cmd) {}
