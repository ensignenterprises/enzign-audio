package main

import (
	"bufio"
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"
)

const childMode = "ENZIGN_TRAY_TEST_CHILD"

// TestMain lets the test binary stand in for the server.
func TestMain(m *testing.M) {
	switch os.Getenv(childMode) {
	case "serve": // until standard input closes, then take note of a clean stop
		_, _ = io.Copy(io.Discard, bufio.NewReader(os.Stdin))
		if err := os.WriteFile(os.Getenv("ENZIGN_TRAY_TEST_FILE"), []byte("stopped"), 0o600); err != nil {
			os.Exit(1)
		}
		os.Exit(0)
	case "crash":
		os.Exit(3)
	case "hang":
		time.Sleep(time.Minute)
		os.Exit(0)
	}
	os.Exit(m.Run())
}

func child(t *testing.T, mode, file string) func() *exec.Cmd {
	t.Helper()
	return func() *exec.Cmd {
		cmd := exec.CommandContext(context.WithoutCancel(t.Context()), os.Args[0]) //nolint:gosec // this test binary
		cmd.Env = append(os.Environ(), childMode+"="+mode, "ENZIGN_TRAY_TEST_FILE="+file)
		return cmd
	}
}

func TestStopLetsTheServerFinish(t *testing.T) {
	file := filepath.Join(t.TempDir(), "note")
	ctx, cancel := context.WithCancel(t.Context())
	s := supervisor{
		command: child(t, "serve", file), started: func(*exec.Cmd) { cancel() },
		stopped: func(err error) { t.Errorf("the server ended by itself: %v", err) }, stopTimeout: 20 * time.Second,
	}
	s.run(ctx)
	if note, err := os.ReadFile(file); err != nil || string(note) != "stopped" {
		t.Fatalf("the server did not stop cleanly: %q, %v", note, err)
	}
}

func TestAStuckServerIsEnded(t *testing.T) {
	ctx, cancel := context.WithCancel(t.Context())
	s := supervisor{
		command: child(t, "hang", ""), started: func(*exec.Cmd) { cancel() },
		stopped: func(error) {}, stopTimeout: 50 * time.Millisecond,
	}
	begun := time.Now()
	s.run(ctx)
	if time.Since(begun) > 20*time.Second {
		t.Fatal("waited for a server that doesn't stop")
	}
}

func TestACrashedServerStartsAgainMoreSlowly(t *testing.T) {
	ctx, cancel := context.WithCancel(t.Context())
	var starts atomic.Int32
	var times []time.Time
	s := supervisor{
		command: child(t, "crash", ""), started: func(*exec.Cmd) { times = append(times, time.Now()) },
		stopped: func(err error) {
			if err == nil {
				t.Error("a crash was reported as a clean end")
			}
			if starts.Add(1) == 4 {
				cancel()
			}
		},
		minDelay: 40 * time.Millisecond, maxDelay: 10 * time.Second,
	}
	s.run(ctx)
	if starts.Load() != 4 {
		t.Fatalf("%d starts", starts.Load())
	}
	for i, least := range []time.Duration{40, 80, 160} {
		if gap := times[i+1].Sub(times[i]); gap < least*time.Millisecond {
			t.Errorf("start %d came after %v, want at least %v", i+2, gap, least*time.Millisecond)
		}
	}
}

func TestAMissingServerIsReported(t *testing.T) {
	ctx, cancel := context.WithCancel(t.Context())
	var got error
	s := supervisor{
		command: func() *exec.Cmd {
			return exec.CommandContext(context.WithoutCancel(t.Context()), filepath.Join(t.TempDir(), "missing")) //nolint:gosec // a missing file
		},
		started: func(*exec.Cmd) { t.Error("started a missing program") },
		stopped: func(err error) { got = err; cancel() },
	}
	s.run(ctx)
	if got == nil {
		t.Fatal(fmt.Errorf("no error for a missing program"))
	}
}
