//go:build linux

package media

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestTranscodeCancellationKillsProcessGroup(t *testing.T) {
	dir := t.TempDir()
	ready := filepath.Join(dir, "ready")
	t.Setenv("MEDIA_TEST_READY", ready)
	binary := filepath.Join(dir, "ffmpeg")
	// A configured FFmpeg wrapper can leave a worker with its stdout
	// open. The process group must be canceled, including that worker.
	script := "#!/bin/sh\nsleep 30 &\nchild=$!\nprintf '%s %s\\n' \"$$\" \"$child\" > \"$MEDIA_TEST_READY\"\nwait \"$child\"\n"
	if err := os.WriteFile(binary, []byte(script), 0o700); err != nil {
		t.Fatal(err)
	}
	input, err := os.CreateTemp(dir, "source-")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = input.Close() }()

	service := New(nil, binary)
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	req := httptest.NewRequestWithContext(ctx, http.MethodGet, "/", nil)
	result := make(chan error, 1)
	go func() {
		result <- service.transcode(httptest.NewRecorder(), req, Source{File: input})
	}()

	pids := waitForProcessIDs(t, ready)
	// Exhaust the remaining slots without starting another process.
	for len(service.slots) < cap(service.slots) {
		service.slots <- struct{}{}
	}
	if err := service.transcode(httptest.NewRecorder(), req, Source{File: input}); !errors.Is(err, errBusy) {
		t.Fatalf("transcode at capacity returned %v", err)
	}
	for i := 1; i < cap(service.slots); i++ {
		<-service.slots
	}
	cancel()
	select {
	case err := <-result:
		if !errors.Is(err, errTranscode) {
			t.Fatalf("canceled transcode returned %v", err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("transcode did not exit after cancellation")
	}
	for _, pid := range pids {
		waitForProcessExit(t, pid)
	}
	if len(service.slots) != 0 {
		t.Fatal("the canceled transcode did not release its slot")
	}
}

func waitForProcessIDs(t *testing.T, ready string) []int {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		b, err := os.ReadFile(ready)
		ids := strings.Fields(string(b))
		if err == nil && len(ids) == 2 && strings.HasSuffix(string(b), "\n") {
			pids := make([]int, 0, len(ids))
			for _, id := range ids {
				pid, err := strconv.Atoi(id)
				if err != nil || pid <= 1 {
					t.Fatalf("invalid process ID %q", id)
				}
				pids = append(pids, pid)
			}
			return pids
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatal("FFmpeg wrapper did not report its process IDs")
	return nil
}

func waitForProcessExit(t *testing.T, pid int) {
	t.Helper()
	deadline := time.Now().Add(time.Second)
	path := filepath.Join("/proc", strconv.Itoa(pid), "stat")
	for time.Now().Before(deadline) {
		b, err := os.ReadFile(path)
		// A killed grandchild may briefly remain until the test system's
		// init process reaps it.
		if errors.Is(err, os.ErrNotExist) || strings.Contains(string(b), ") Z ") {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Errorf("canceled process %d did not exit", pid)
}
