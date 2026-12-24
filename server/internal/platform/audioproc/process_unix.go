//go:build unix

package audioproc

import (
	"os/exec"
	"syscall"
)

// configureKill runs the child in its own process group and kills the group on
// cancellation, so children of a wrapper script don't outlive the deadline.
func configureKill(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.Cancel = func() error {
		return syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL)
	}
}

// LowerPriority lets everything else on the machine run before a started child.
func LowerPriority(cmd *exec.Cmd) {
	const background = 10
	_ = syscall.Setpriority(syscall.PRIO_PGRP, cmd.Process.Pid, background)
}
