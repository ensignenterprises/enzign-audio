//go:build linux && (amd64 || arm64)

package main

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"runtime"
	"strings"
	"syscall"
	"testing"
	"time"
	"unsafe"

	"golang.org/x/sys/unix"
)

const privacyChild = "ENZIGN_AUDIO_PRIVACY_TEST_CHILD"

func TestServerMakesNoOutboundConnections(t *testing.T) {
	executable, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
	defer cancel()
	command := func(mode string) *exec.Cmd {
		cmd := exec.CommandContext(ctx, executable, "-test.run=^TestPrivacyChild$")
		cmd.Env = append(os.Environ(), privacyChild+"="+mode)
		return cmd
	}

	// Confirm the kernel guard kills a real socket attempt before trusting it.
	output, err := command("probe").CombinedOutput()
	var exitErr *exec.ExitError
	if !errors.As(err, &exitErr) {
		t.Fatalf("privacy guard let the probe finish: %v\n%s", err, output)
	}
	if exitErr.ExitCode() == 77 {
		// CI must run the guard; a silent skip would hide a privacy regression.
		if os.Getenv("CI") != "" {
			t.Fatalf("kernel socket guard unavailable in CI: %s", output)
		}
		t.Skipf("kernel socket guard unavailable: %s", output)
	}
	if signal := exitErr.Sys().(syscall.WaitStatus).Signal(); signal != syscall.SIGSYS {
		t.Fatalf("socket probe exit: %v\n%s", err, output)
	}

	addr := &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1)}
	listener, err := net.ListenTCP("tcp4", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = listener.Close() }()
	file, err := listener.File()
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = file.Close() }()
	base := "http://" + listener.Addr().String()

	cmd := command("server")
	cmd.Env = append(cmd.Env, "ENZIGN_AUDIO_PRIVACY_TEST_DATA_DIR="+t.TempDir())
	cmd.ExtraFiles = []*os.File{file}
	var serverLog bytes.Buffer
	cmd.Stdout, cmd.Stderr = &serverLog, &serverLog
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() {
		_ = cmd.Process.Signal(os.Interrupt)
		if err := cmd.Wait(); err != nil {
			t.Errorf("guarded server exit: %v\n%s", err, &serverLog)
		}
	}()
	// Leave the listener open only in the child so an early exit fails the client.
	_ = listener.Close()
	_ = file.Close()

	transport := &http.Transport{}
	defer transport.CloseIdleConnections()
	client := &http.Client{
		Transport: transport,
		Timeout:   5 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
	exercisePrivacyRoutes(t, client, base)
}

func exercisePrivacyRoutes(t *testing.T, client *http.Client, base string) {
	t.Helper()
	for _, test := range []struct {
		method string
		path   string
		body   string
		status int
	}{
		// Add each library request as a row here when its endpoint lands.
		// The guard also kills child processes such as FFprobe that open a
		// socket, but only the server's exit is observed here. A killed
		// FFprobe shows up as a probe failure that isn't ErrInvalidMedia, so
		// a scan row must also assert that the scan reported no such
		// failures for the synthetic fixtures.
		{http.MethodGet, "/api/v1/system/health", "", http.StatusOK},
		{http.MethodGet, "/api/v1/system/info", "", http.StatusOK},
		{http.MethodGet, "/api/v1/unknown", "", http.StatusNotFound},
		{http.MethodPost, "/api/v1/system/health", "", http.StatusMethodNotAllowed},
	} {
		t.Run(test.method+" "+test.path, func(t *testing.T) {
			req, err := http.NewRequestWithContext(t.Context(), test.method, base+test.path, strings.NewReader(test.body))
			if err != nil {
				t.Fatal(err)
			}
			if test.body != "" {
				req.Header.Set("Content-Type", "application/json")
			}
			resp, err := client.Do(req)
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = resp.Body.Close() }()
			if _, err := io.Copy(io.Discard, resp.Body); err != nil {
				t.Fatal(err)
			}
			if resp.StatusCode != test.status {
				t.Fatalf("status = %d, want %d", resp.StatusCode, test.status)
			}
		})
	}
}

func TestPrivacyChild(t *testing.T) {
	mode := os.Getenv(privacyChild)
	if mode == "" {
		return
	}
	if err := guardSockets(); err != nil {
		if mode == "probe" && (errors.Is(err, unix.ENOSYS) || errors.Is(err, unix.EINVAL) ||
			errors.Is(err, unix.EPERM) || errors.Is(err, unix.EACCES)) {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(77)
		}
		t.Fatal(err)
	}
	if mode == "probe" {
		fd, err := unix.Socket(unix.AF_INET, unix.SOCK_STREAM, 0)
		if err == nil {
			_ = unix.Close(fd)
		}
		t.Fatalf("socket attempt survived the kernel guard: %v", err)
	}

	// The parent passes its listening socket as fd 3, because the guard
	// forbids creating sockets. Production binds with net.Listen instead,
	// which never resolves names: config accepts only IP literals.
	// Every server thread and descendant inherits the filter, including any
	// FFprobe process.
	file := os.NewFile(3, "privacy-test-listener")
	listener, err := net.FileListener(file)
	_ = file.Close()
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = listener.Close() }()
	args := []string{"-data-dir", os.Getenv("ENZIGN_AUDIO_PRIVACY_TEST_DATA_DIR")}
	if err := run(args, func(string) string { return "" }, func(string, string) (net.Listener, error) {
		return listener, nil
	}); err != nil {
		t.Fatal(err)
	}
}

func guardSockets() error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := unix.Prctl(unix.PR_SET_DUMPABLE, 0, 0, 0, 0); err != nil {
		return fmt.Errorf("disable core dumps for privacy test: %w", err)
	}
	if err := unix.Prctl(unix.PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0); err != nil {
		return fmt.Errorf("enable no-new-privileges for privacy test: %w", err)
	}
	const loadSyscall = unix.BPF_LD | unix.BPF_W | unix.BPF_ABS
	const match = unix.BPF_JMP | unix.BPF_JEQ | unix.BPF_K
	const verdict = unix.BPF_RET | unix.BPF_K
	filter := [...]unix.SockFilter{
		{Code: loadSyscall, K: 0}, // offsetof(seccomp_data, nr)
		{Code: match, K: unix.SYS_SOCKET, Jt: 1},
		{Code: match, K: unix.SYS_CONNECT, Jf: 1},
		{Code: verdict, K: unix.SECCOMP_RET_KILL_PROCESS},
		{Code: verdict, K: unix.SECCOMP_RET_ALLOW},
	}
	program := unix.SockFprog{Len: uint16(len(filter)), Filter: &filter[0]}
	result, _, errno := unix.Syscall(unix.SYS_SECCOMP, unix.SECCOMP_SET_MODE_FILTER,
		unix.SECCOMP_FILTER_FLAG_TSYNC, uintptr(unsafe.Pointer(&program)))
	runtime.KeepAlive(filter)
	if errno != 0 {
		return fmt.Errorf("install process socket guard: %w", errno)
	}
	if result != 0 {
		return fmt.Errorf("socket guard did not synchronize with thread %d", result)
	}
	return nil
}
