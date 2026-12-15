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
	source := Source{File: verifyTestFile(t, input)}

	service := New(nil, binary)
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	req := httptest.NewRequestWithContext(ctx, http.MethodGet, "/", nil)
	result := make(chan error, 1)
	go func() {
		result <- service.transcode(httptest.NewRecorder(), req, source, cacheKey{})
	}()

	pids := waitForProcessIDs(t, ready)
	// Exhaust the remaining slots without starting another process.
	for len(service.slots) < cap(service.slots) {
		service.slots <- struct{}{}
	}
	w := httptest.NewRecorder()
	err = service.transcode(w, req, source, cacheKey{})
	if !errors.Is(err, errBusy) {
		t.Fatalf("transcode at capacity returned %v", err)
	}
	writeMediaError(w, req, err)
	if w.Code != http.StatusServiceUnavailable || w.Header().Get("Retry-After") != "1" ||
		w.Header().Get("Content-Type") != "application/problem+json" {
		t.Fatalf("transcode at capacity response = %d, %v", w.Code, w.Header())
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

func TestTranscodeEditKillsProcessGroup(t *testing.T) {
	for _, started := range []bool{false, true} {
		name := "before response"
		if started {
			name = "after first write"
		}
		t.Run(name, func(t *testing.T) {
			dir := t.TempDir()
			binary, ready := filepath.Join(dir, "ffmpeg"), filepath.Join(dir, "ready")
			t.Setenv("MEDIA_TEST_READY", ready)
			script := "#!/bin/sh\nsleep 30 &\nchild=$!\nprintf '%s %s\\n' \"$$\" \"$child\" > \"$MEDIA_TEST_READY\"\n"
			if started {
				script += "printf 'synthetic transcode'\n"
			}
			script += "wait \"$child\"\n"
			if err := os.WriteFile(binary, []byte(script), 0o700); err != nil {
				t.Fatal(err)
			}
			input, err := os.CreateTemp(dir, "source-")
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = input.Close() }()
			source := Source{File: verifyTestFile(t, input)}
			service := New(nil, binary)
			ctx, cancel := context.WithCancel(t.Context())
			defer cancel()
			r := httptest.NewRequestWithContext(ctx, http.MethodGet, "/", nil)
			w := &notifyingRecorder{ResponseRecorder: httptest.NewRecorder(), flushed: make(chan struct{})}
			done := make(chan any, 1)
			go func() {
				defer func() { done <- recover() }()
				if err := service.transcode(w, r, source, cacheKey{}); err != nil {
					writeMediaError(w, r, err)
				}
			}()

			pids := waitForProcessIDs(t, ready)
			if started {
				select {
				case <-w.flushed:
				case <-time.After(3 * time.Second):
					t.Fatal("transcode did not start streaming")
				}
			}
			if err := os.WriteFile(input.Name(), []byte("edited synthetic source"), 0o600); err != nil {
				t.Fatal(err)
			}
			select {
			case abort := <-done:
				if started {
					if abort != http.ErrAbortHandler || w.Body.String() != "synthetic transcode" { //nolint:errorlint // Match the HTTP abort sentinel.
						t.Fatalf("started transcode ended with %v and body %q", abort, w.Body)
					}
				} else if abort != nil || w.Code != http.StatusConflict || w.Header().Get("Content-Type") != "application/problem+json" {
					t.Fatalf("unstarted transcode ended with %v, status %d and headers %v", abort, w.Code, w.Header())
				}
			case <-time.After(3 * time.Second):
				t.Fatal("transcode did not stop after the source was edited")
			}
			for _, pid := range pids {
				waitForProcessExit(t, pid)
			}
			if len(service.slots) != 0 {
				t.Fatal("the changed source's transcode did not release its slot")
			}
		})
	}
}

type notifyingRecorder struct {
	*httptest.ResponseRecorder
	flushed chan struct{}
}

func (w *notifyingRecorder) Flush() {
	w.ResponseRecorder.Flush()
	close(w.flushed)
}

type verifiedTestFile struct {
	*os.File
	original os.FileInfo
}

func verifyTestFile(t *testing.T, file *os.File) verifiedTestFile {
	t.Helper()
	info, err := file.Stat()
	if err != nil {
		t.Fatal(err)
	}
	return verifiedTestFile{File: file, original: info}
}

func (f verifiedTestFile) OSFile() *os.File { return f.File }

func (f verifiedTestFile) Unchanged() bool {
	info, err := f.Stat()
	return err == nil && info.Size() == f.original.Size() && info.ModTime().Equal(f.original.ModTime())
}

func (f verifiedTestFile) Read(p []byte) (int, error) {
	if !f.Unchanged() {
		return 0, ErrChanged
	}
	n, err := f.File.Read(p)
	if !f.Unchanged() {
		return 0, ErrChanged
	}
	return n, err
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
