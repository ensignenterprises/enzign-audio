//go:build unix

package main

import (
	"os"
	"testing"
)

// A live socket that doesn't answer a probe, here because its mode blocks
// connecting, still belongs to the running server and must not be replaced.
func TestAdminSocketKeepsLiveSocketItCannotProbe(t *testing.T) {
	if os.Geteuid() == 0 {
		t.Skip("root connects regardless of the socket's mode")
	}
	path := adminSocket(t.TempDir())
	first, err := listen("unix", path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = first.Close() }()
	if err := os.Chmod(path, 0); err != nil {
		t.Fatal(err)
	}
	if second, err := listen("unix", path); err == nil {
		_ = second.Close()
		t.Fatal("a second server bound the admin socket")
	}
	if _, err := os.Lstat(path); err != nil {
		t.Fatalf("the live socket was removed: %v", err)
	}
}
