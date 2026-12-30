package main

import (
	"bytes"
	"context"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"rsc.io/qr"

	"github.com/ensignenterprises/enzign-audio/server/internal/app"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// serveAdmin runs the app on dataDir's admin socket, with remote access
// off so no test reaches a relay.
func serveAdmin(t *testing.T, dataDir string) {
	t.Helper()
	cfg := config.Defaults()
	cfg.Remote = false
	database, err := db.Open(filepath.Join(dataDir, "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	application, err := app.New(t.Context(), cfg, slog.New(slog.NewTextHandler(io.Discard, nil)), database, netip.MustParseAddrPort("127.0.0.1:8090"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(context.Background()) })
	ln, err := listen("unix", adminSocket(dataDir))
	if err != nil {
		t.Fatal(err)
	}
	srv := &http.Server{Handler: app.LocalAdmin(application), ReadHeaderTimeout: time.Second}
	go func() { _ = srv.Serve(ln) }()
	t.Cleanup(func() { _ = srv.Close() })
}

func admin(dataDir string, args ...string) (string, error) {
	var out bytes.Buffer
	err := runAdmin(append(args, "-data-dir", dataDir), func(string) string { return "" }, &out)
	return out.String(), err
}

func TestAdminCommands(t *testing.T) {
	dataDir := t.TempDir()
	if _, err := admin(dataDir, "devices"); err == nil || !strings.Contains(err.Error(), "cannot reach the server") {
		t.Fatalf("devices without a server: %v", err)
	}
	serveAdmin(t, dataDir)

	if info, err := os.Stat(adminSocket(dataDir)); err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("admin socket mode = %v, %v; want 0600", info.Mode(), err)
	}
	if out, err := admin(dataDir, "devices"); err != nil || !strings.Contains(out, "No paired devices") {
		t.Fatalf("devices = %q, %v", out, err)
	}
	if output, err := admin(dataDir, "pair", "Owner"); err != nil ||
		!strings.Contains(output, "home network") || !strings.Contains(output, "pin=") {
		t.Fatalf("pair with remote access off: %v", err)
	}
	if _, err := admin(dataDir, "revoke", "missing"); err == nil || !strings.Contains(err.Error(), "device not found") {
		t.Fatalf("revoke unknown device: %v", err)
	}
	if _, err := admin(dataDir, "approve", "missing"); err == nil || !strings.Contains(err.Error(), "device not found") {
		t.Fatalf("approve unknown device: %v", err)
	}
	if _, err := admin(dataDir, "pair", "Owner", "-valid", "1h"); err == nil ||
		!strings.Contains(err.Error(), "home-only codes last 5") {
		t.Fatalf("long code with remote access off: %v", err)
	}
	for _, args := range [][]string{
		{"pair"}, {"pair", "a", "b"}, {"revoke"}, {"approve"}, {"devices", "extra"}, {"pair", "Owner", "-valid", "90s"},
		{"add-profile"}, {"rename-profile", "a"}, {"delete-profile"}, {"profiles", "extra"},
	} {
		if _, err := admin(dataDir, args...); err == nil || !strings.Contains(err.Error(), "usage:") {
			t.Errorf("%q: %v, want usage", args, err)
		}
	}
}

func TestAdminProfileCommands(t *testing.T) {
	dataDir := t.TempDir()
	serveAdmin(t, dataDir)
	if out, err := admin(dataDir, "add-profile", "Test Friend"); err != nil || !strings.Contains(out, "member") {
		t.Fatalf("add-profile = %q, %v", out, err)
	}
	if _, err := admin(dataDir, "add-profile", "test friend"); err == nil || !strings.Contains(err.Error(), "already in use") {
		t.Fatalf("duplicate add-profile: %v", err)
	}
	if out, err := admin(dataDir, "add-profile", "-admin", "Test Second Admin"); err != nil || !strings.Contains(out, "admin") {
		t.Fatalf("add-profile -admin = %q, %v", out, err)
	}
	if out, err := admin(dataDir, "rename-profile", "TEST FRIEND", "Test Pal"); err != nil || !strings.Contains(out, "Test Pal") {
		t.Fatalf("rename-profile = %q, %v", out, err)
	}
	if out, err := admin(dataDir, "pair", "-profile", "test pal"); err != nil || !strings.Contains(out, "pin=") {
		t.Fatalf("pair -profile = %q, %v", out, err)
	}
	out, err := admin(dataDir, "profiles")
	if err != nil || !strings.Contains(out, "Test Pal") || !strings.Contains(out, "member") || !strings.Contains(out, "Owner") {
		t.Fatalf("profiles = %q, %v", out, err)
	}
	if _, err := admin(dataDir, "delete-profile", "Test Pal"); err == nil || !strings.Contains(err.Error(), "-yes") {
		t.Fatalf("delete-profile without -yes: %v", err)
	}
	if out, err := admin(dataDir, "delete-profile", "Test Pal", "-yes"); err != nil || !strings.Contains(out, "Deleted") {
		t.Fatalf("delete-profile = %q, %v", out, err)
	}
	if _, err := admin(dataDir, "delete-profile", "Nobody", "-yes"); err == nil || !strings.Contains(err.Error(), "no profile") {
		t.Fatalf("delete unknown profile: %v", err)
	}
	if out, err := admin(dataDir, "profiles"); err != nil || strings.Contains(out, "Test Pal") {
		t.Fatalf("profiles after delete = %q, %v", out, err)
	}
}

func TestAdminSocketRefusesLiveOrForeignFiles(t *testing.T) {
	dataDir := t.TempDir()
	serveAdmin(t, dataDir)
	if _, err := listen("unix", adminSocket(dataDir)); err == nil || !strings.Contains(err.Error(), "in use") {
		t.Fatalf("second server took the live socket: %v", err)
	}
	// The refused server left the first one's socket in place and reachable.
	if out, err := admin(dataDir, "devices"); err != nil || !strings.Contains(out, "No paired devices") {
		t.Fatalf("first server's socket after a refused start: %q, %v", out, err)
	}

	other := t.TempDir()
	path := adminSocket(other)
	if err := os.WriteFile(path, []byte("keep"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := listen("unix", path); err == nil {
		t.Fatal("replaced a regular file with the admin socket")
	}

	// A socket left by a server that stopped is replaced.
	stale, err := net.Listen("unix", adminSocket(t.TempDir()))
	if err != nil {
		t.Fatal(err)
	}
	stale.(*net.UnixListener).SetUnlinkOnClose(false)
	_ = stale.Close()
	ln, err := listen("unix", stale.Addr().String())
	if err != nil {
		t.Fatalf("stale socket: %v", err)
	}
	_ = ln.Close()
}

func TestQRCode(t *testing.T) {
	const text = "enzign-audio://pair?addr=test&code=TEST"
	var out bytes.Buffer
	if err := writeQR(&out, text); err != nil {
		t.Fatal(err)
	}
	code, err := qr.Encode(text, qr.L)
	if err != nil {
		t.Fatal(err)
	}
	// Read the half blocks back and compare every module, border included.
	lines := strings.Split(strings.TrimSuffix(out.String(), "\n"), "\n")
	const quiet = 2
	if len(lines) != (code.Size+2*quiet+1)/2 {
		t.Fatalf("QR code has %d lines for %d modules", len(lines), code.Size)
	}
	for row, line := range lines {
		line = strings.TrimSuffix(strings.TrimPrefix(line, "\x1b[30;47m"), "\x1b[0m")
		for col, r := range []rune(line) {
			x, y := col-quiet, 2*row-quiet
			top, bottom := r == '█' || r == '▀', r == '█' || r == '▄'
			if top != code.Black(x, y) || bottom != code.Black(x, y+1) {
				t.Fatalf("module mismatch at line %d column %d", row, col)
			}
		}
	}
	if err := writeQR(io.Discard, strings.Repeat("x", 4000)); err == nil {
		t.Fatal("encoded text too long for a QR code")
	}
}

func TestEmptyDuplicatesCommand(t *testing.T) {
	dir := t.TempDir()
	serveAdmin(t, dir)
	if out, err := admin(dir, "duplicates"); err != nil || out != "" {
		t.Fatalf("report %q: %v", out, err)
	}
}

func TestSetupCommandPrintsAnAddress(t *testing.T) {
	dataDir := t.TempDir()
	serveAdmin(t, dataDir)
	out, err := admin(dataDir, "setup")
	if err != nil || !strings.Contains(out, "\nhttp://127.0.0.1:") || !strings.Contains(out, "/#") {
		t.Fatalf("setup = %q, %v", out, err)
	}
}
