package main

import (
	"context"
	"io"
	"os/exec"
	"time"
)

// supervisor keeps the server running until its context ends.
type supervisor struct {
	// command builds the server's command. Its standard input stays open while
	// the server should run: closing it asks the server to stop.
	command func() *exec.Cmd
	// started is told about each new process, and stopped why it ended.
	started func(*exec.Cmd)
	stopped func(error)

	stopTimeout        time.Duration
	minDelay, maxDelay time.Duration
}

// run starts the server again whenever it ends, waiting longer each time it
// doesn't last. It returns once the server has stopped after ctx ended.
func (s supervisor) run(ctx context.Context) {
	delay := s.minDelay
	for ctx.Err() == nil {
		begun := time.Now()
		err := s.once(ctx)
		if ctx.Err() != nil {
			return
		}
		s.stopped(err)
		if time.Since(begun) > s.maxDelay {
			delay = s.minDelay
		}
		select {
		case <-ctx.Done():
		case <-time.After(delay):
		}
		delay = min(delay*2, s.maxDelay)
	}
}

func (s supervisor) once(ctx context.Context) error {
	cmd := s.command()
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return err
	}
	if err := cmd.Start(); err != nil {
		return err
	}
	s.started(cmd)
	ended := make(chan error, 1)
	go func() { ended <- cmd.Wait() }()
	select {
	case err := <-ended:
		return err
	case <-ctx.Done():
	}
	return stopServer(cmd, stdin, ended, s.stopTimeout)
}

// stopServer lets the server finish its requests and close its database.
func stopServer(cmd *exec.Cmd, stdin io.Closer, ended <-chan error, timeout time.Duration) error {
	_ = stdin.Close()
	select {
	case err := <-ended:
		return err
	case <-time.After(timeout):
		_ = cmd.Process.Kill()
		return <-ended
	}
}
