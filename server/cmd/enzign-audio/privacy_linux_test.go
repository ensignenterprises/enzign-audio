//go:build linux && (amd64 || arm64)

package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"syscall"
	"testing"
	"time"
	"unsafe"

	"golang.org/x/sys/unix"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const privacyChild = "ENZIGN_AUDIO_PRIVACY_TEST_CHILD"
const privacyLibrary = "ENZIGN_AUDIO_PRIVACY_TEST_LIBRARY"

const libraryAPI = "/api/v1/library"

func TestServerMakesNoOutboundConnections(t *testing.T) {
	fixtures := privacyFixtures(t)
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
	base := "https://" + listener.Addr().String()
	dataDir := t.TempDir()
	adminPath := adminSocket(dataDir)
	admin, err := net.ListenUnix("unix", &net.UnixAddr{Name: adminPath, Net: "unix"})
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = admin.Close() }()
	adminFile, err := admin.File()
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = adminFile.Close() }()

	cmd := command("server")
	cmd.Env = append(cmd.Env, "ENZIGN_AUDIO_PRIVACY_TEST_DATA_DIR="+dataDir, privacyLibrary+"="+fixtures)
	cmd.ExtraFiles = []*os.File{file, adminFile}
	var serverLog bytes.Buffer
	var sensitive []string
	cmd.Stdout, cmd.Stderr = &serverLog, &serverLog
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() {
		_ = cmd.Process.Signal(os.Interrupt)
		if err := cmd.Wait(); err != nil {
			t.Errorf("guarded server exit: %v", err)
		}
		for _, value := range sensitive {
			if value != "" && strings.Contains(serverLog.String(), value) {
				t.Error("guarded server logged private pairing data")
			}
		}
	}()
	// Leave the listeners open only in the child so an early exit fails the client.
	admin.SetUnlinkOnClose(false)
	_ = listener.Close()
	_ = file.Close()
	_ = admin.Close()
	_ = adminFile.Close()

	qr := readHomeQR(t, dataDir, "-home-only") // remote access is enabled in the guarded child
	if qr.Get("addr") != base {
		t.Fatal("guarded server did not advertise its bound port")
	}
	sensitive = append(sensitive, qr.Get("code"), qr.Get("id"))
	paired := redeemLAN(t, pinnedLANClient(t, base, qr.Get("pin"), ""), qr, http.StatusOK)
	sensitive = append(sensitive, paired.Lan.Credential, "Test Phone")
	t.Run("admin socket", func(t *testing.T) { exercisePrivacyAdmin(t, adminPath, paired.DeviceId) })
	client := pinnedLANClient(t, base, paired.Lan.Pin, paired.Lan.Credential)
	exercisePrivacyRoutes(t, client, base)
	if fixtures != "" {
		t.Run("library scan, browse and playback", func(t *testing.T) { exercisePrivacyLibrary(t, client, base) })
	}
}

func exercisePrivacyRoutes(t *testing.T, client *http.Client, base string) {
	t.Helper()
	for _, test := range []struct {
		method string
		path   string
		body   string
		status int
	}{
		{http.MethodGet, "/api/v1/system/health", "", http.StatusOK},
		{http.MethodGet, "/api/v1/system/info", "", http.StatusOK},
		{http.MethodGet, "/api/v1/unknown", "", http.StatusNotFound},
		{http.MethodPost, "/api/v1/system/health", "", http.StatusMethodNotAllowed},
		{http.MethodGet, "/api/v1/devices", "", http.StatusOK},
		{http.MethodPost, "/api/v1/devices/pairings", `{"profileName":"Owner","homeOnly":true}`, http.StatusCreated},
		{http.MethodPost, "/api/v1/devices/pairings/redeem", `{"code":"x","deviceName":"Phone"}`, http.StatusForbidden},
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

// exercisePrivacyAdmin lists the home-only device as the local administrator.
func exercisePrivacyAdmin(t *testing.T, socket, deviceID string) {
	transport := &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		var d net.Dialer
		return d.DialContext(ctx, "unix", socket)
	}}
	defer transport.CloseIdleConnections()
	client := &http.Client{Transport: transport, Timeout: 5 * time.Second}
	resp, err := client.Get("http://admin/api/v1/devices")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	var list apigen.DeviceList
	if err := json.NewDecoder(resp.Body).Decode(&list); err != nil || resp.StatusCode != http.StatusOK || len(list.Items) != 1 || list.Items[0].Id != deviceID {
		t.Fatalf("admin device list = %d %+v, %v", resp.StatusCode, list, err)
	}
}

func privacyFixtures(t *testing.T) string {
	t.Helper()
	for _, program := range []string{"ffmpeg", "ffprobe"} {
		if _, err := exec.LookPath(program); err != nil {
			t.Logf("library privacy test needs %s", program)
			return ""
		}
	}
	dir := t.TempDir()
	generate := exec.CommandContext(t.Context(), "go", "run", ".", "-out", dir)
	generate.Dir = "../../../tests/fixtures"
	if data, err := generate.CombinedOutput(); err != nil {
		t.Fatalf("generate fixtures: %v\n%s", err, data)
	}
	for kind, name := range map[string]string{"music": "tagged.mp3", "spoken": "chapters.m4b"} {
		root := filepath.Join(dir, kind)
		if err := os.Mkdir(root, 0o750); err != nil {
			t.Fatal(err)
		}
		if err := os.Rename(filepath.Join(dir, name), filepath.Join(root, name)); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

func exercisePrivacyLibrary(t *testing.T, client *http.Client, origin string) {
	t.Helper()
	base := origin + libraryAPI
	scan := privacyJSON[apigen.LibraryScan](t, client, http.MethodPost, base+"/scans", http.StatusAccepted)
	timeout := time.NewTimer(10 * time.Second)
	defer timeout.Stop()
	ticker := time.NewTicker(10 * time.Millisecond)
	defer ticker.Stop()
	for scan.State == apigen.Running {
		select {
		case <-timeout.C:
			t.Fatal("guarded scan did not finish")
		case <-ticker.C:
			scan = privacyJSON[apigen.LibraryScan](t, client, http.MethodGet, base+"/scans/"+scan.Id, http.StatusOK)
		}
	}
	// FFprobe inherits the socket guard. Every fixture must be indexed, so
	// a killed child process cannot pass as a successful scan.
	if scan.State != apigen.Completed || scan.Skipped != 0 || scan.Added+scan.Unchanged != 2 {
		t.Fatalf("guarded scan = %+v", scan)
	}
	albums := privacyJSON[apigen.LibraryAlbumPage](t, client, http.MethodGet, base+"/albums", http.StatusOK)
	books := privacyJSON[apigen.LibraryBookPage](t, client, http.MethodGet, base+"/books", http.StatusOK)
	if len(albums.Items) != 1 || len(books.Items) != 1 {
		t.Fatalf("guarded catalog = %+v albums, %+v books", albums, books)
	}
	album := privacyJSON[apigen.LibraryAlbumDetail](t, client, http.MethodGet, base+"/albums/"+albums.Items[0].Id, http.StatusOK)
	book := privacyJSON[apigen.LibraryBookDetail](t, client, http.MethodGet, base+"/books/"+books.Items[0].Id, http.StatusOK)
	privacyJSON[apigen.LibraryArtistPage](t, client, http.MethodGet, base+"/artists", http.StatusOK)
	privacyJSON[apigen.LibrarySearchPage](t, client, http.MethodGet, base+"/search?q=fixture", http.StatusOK)
	if len(album.Tracks) != 1 || len(book.Parts) != 1 {
		t.Fatalf("guarded catalog has %d tracks and %d parts", len(album.Tracks), len(book.Parts))
	}
	exercisePrivacyMedia(t, client, origin+book.Parts[0].MediaUrl, "bytes", false)
	exercisePrivacyMedia(t, client, origin+album.Tracks[0].MediaUrl+"?formats=mp4:aac", "none", true)

}

func exercisePrivacyMedia(t *testing.T, client *http.Client, url, ranges string, transcoded bool) {
	t.Helper()
	for _, method := range []string{http.MethodHead, http.MethodGet} {
		func() {
			req, err := http.NewRequestWithContext(t.Context(), method, url, nil)
			if err != nil {
				t.Fatal(err)
			}
			resp, err := client.Do(req)
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = resp.Body.Close() }()
			body, err := io.ReadAll(resp.Body)
			if err != nil || resp.StatusCode != http.StatusOK || resp.Header.Get("Content-Type") != "audio/mp4" ||
				resp.Header.Get("Accept-Ranges") != ranges {
				t.Fatalf("guarded media %s: status %d, headers %v, read %v", method, resp.StatusCode, resp.Header, err)
			}
			if method == http.MethodHead && len(body) != 0 {
				t.Fatal("guarded media HEAD has a body")
			}
			if method == http.MethodGet && (len(body) == 0 || transcoded &&
				(!bytes.Contains(body, []byte("moof")) || !bytes.Contains(body, []byte("mdat")) ||
					len(resp.TransferEncoding) != 1 || resp.TransferEncoding[0] != "chunked")) {
				t.Fatalf("guarded media did not stream a complete representation: %d bytes", len(body))
			}
		}()
	}
}

func privacyJSON[T any](t *testing.T, client *http.Client, method, url string, status int) T {
	t.Helper()
	req, err := http.NewRequestWithContext(t.Context(), method, url, nil)
	if err != nil {
		t.Fatal(err)
	}
	resp, err := client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	var body T
	if err := json.NewDecoder(resp.Body).Decode(&body); err != nil {
		t.Fatal(err)
	}
	if resp.StatusCode != status {
		t.Fatalf("%s %s returned %d, want %d, body %+v", method, url, resp.StatusCode, status, body)
	}
	return body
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
	// FFprobe and FFmpeg processes.
	listeners := map[string]net.Listener{}
	for fd, network := range map[uintptr]string{3: "tcp", 4: "unix"} {
		file := os.NewFile(fd, "privacy-test-"+network)
		listener, err := net.FileListener(file)
		_ = file.Close()
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = listener.Close() }()
		listeners[network] = listener
	}
	args := []string{"-data-dir", os.Getenv("ENZIGN_AUDIO_PRIVACY_TEST_DATA_DIR"), "-log-level", "debug"}
	if dir := os.Getenv(privacyLibrary); dir != "" {
		args = append(args, "-library", "music="+filepath.Join(dir, "music"), "-library", "spoken="+filepath.Join(dir, "spoken"))
	}
	if err := run(args, func(string) string { return "" }, func(network, _ string) (net.Listener, error) {
		return listeners[network], nil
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
