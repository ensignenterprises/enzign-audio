package main

import (
	"errors"
	"net"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestHTTPServerBoundsRequestReads(t *testing.T) {
	server := newHTTPServer(t.Context(), nil)
	if server.ReadTimeout != 30*time.Second || server.WriteTimeout != 0 {
		t.Fatalf("request read timeout = %v, response write timeout = %v", server.ReadTimeout, server.WriteTimeout)
	}
}

// A server that can't bind its port must exit before touching the database,
// so a failed upgrade never leaves the schema migrated.
func TestRunDoesNotOpenDatabaseWhenListenFails(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = busy.Close() }()
	dataDir := filepath.Join(t.TempDir(), "data")
	err = run([]string{"-listen", busy.Addr().String(), "-data-dir", dataDir}, func(string) string { return "" }, net.Listen)
	if err == nil {
		t.Fatal("run succeeded on a busy port")
	}
	if _, err := os.Stat(dataDir); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("data directory touched after listen failed: %v", err)
	}
}
