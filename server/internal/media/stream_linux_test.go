//go:build linux

package media

import (
	"bufio"
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestStalledMediaClientIsDisconnected(t *testing.T) {
	for _, transcode := range []bool{false, true} {
		name := "original"
		if transcode {
			name = "transcode"
		}
		t.Run(name, func(t *testing.T) {
			dir := t.TempDir()
			ready, binary := filepath.Join(dir, "ready"), filepath.Join(dir, "ffmpeg")
			t.Setenv("MEDIA_TEST_READY", ready)
			script := "#!/bin/sh\nyes &\nchild=$!\nprintf '%s %s\\n' \"$$\" \"$child\" > \"$MEDIA_TEST_READY\"\nwait \"$child\"\n"
			if err := os.WriteFile(binary, []byte(script), 0o700); err != nil {
				t.Fatal(err)
			}
			file, err := os.CreateTemp(dir, "input-")
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = file.Close() }()
			size := int64(0)
			if !transcode {
				size = 64 << 20
				if err := file.Truncate(size); err != nil {
					t.Fatal(err)
				}
			}
			service := New(nil, binary)
			// Only the limit for this kind of stream may end it.
			service.writeTimeout, service.pauseTimeout = 200*time.Millisecond, time.Hour
			if !transcode {
				service.writeTimeout, service.pauseTimeout = time.Hour, 200*time.Millisecond
			}
			source := Source{File: verifyTestFile(t, file), Size: size}
			aborted := make(chan any, 1)
			server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				defer func() {
					failure := recover()
					aborted <- failure
					if failure != nil {
						panic(failure)
					}
				}()
				var err error
				if transcode {
					err = service.transcode(w, r, source, cacheKey{})
				} else {
					err = service.serveOriginal(w, r, "track", "audio/mpeg", source)
				}
				if err != nil {
					writeMediaError(w, r, err)
				}
			}))
			server.Config.ConnContext = func(ctx context.Context, conn net.Conn) context.Context {
				_ = conn.(*net.TCPConn).SetWriteBuffer(4096)
				return ctx
			}
			server.Start()
			defer server.Close()

			address := server.Listener.Addr().(*net.TCPAddr)
			client, err := net.DialTCP("tcp", nil, address)
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = client.Close() }()
			if err := client.SetReadBuffer(4096); err != nil {
				t.Fatal(err)
			}
			if err := client.SetDeadline(time.Now().Add(3 * time.Second)); err != nil {
				t.Fatal(err)
			}
			if _, err := fmt.Fprintf(client, "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n"); err != nil {
				t.Fatal(err)
			}
			response, err := http.ReadResponse(bufio.NewReader(client), nil)
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = response.Body.Close() }()
			if response.StatusCode != http.StatusOK {
				t.Fatalf("stream started with status %d", response.StatusCode)
			}

			// Leave the socket open and stop reading while the server writes.
			select {
			case failure := <-aborted:
				if failure != http.ErrAbortHandler { //nolint:errorlint // Match the HTTP abort sentinel.
					t.Fatalf("stalled stream ended with %v", failure)
				}
			case <-time.After(3 * time.Second):
				t.Fatal("stalled reader kept the handler alive")
			}
			if transcode {
				for _, pid := range waitForProcessIDs(t, ready) {
					waitForProcessExit(t, pid)
				}
				if len(service.slots) != 0 {
					t.Fatal("stalled reader kept a transcode slot")
				}
			}
		})
	}
}

func TestPausedPlayerKeepsItsOriginal(t *testing.T) {
	const size = 8 << 20
	file, err := os.CreateTemp(t.TempDir(), "input-")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = file.Close() }()
	if err := file.Truncate(size); err != nil {
		t.Fatal(err)
	}
	service := New(nil, "")
	service.writeTimeout = 100 * time.Millisecond
	source := Source{File: verifyTestFile(t, file), Size: size}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if err := service.serveOriginal(w, r, "track", "audio/flac", source); err != nil {
			writeMediaError(w, r, err)
		}
	}))
	defer server.Close()
	request, err := http.NewRequestWithContext(t.Context(), http.MethodGet, server.URL, nil)
	if err != nil {
		t.Fatal(err)
	}
	response, err := server.Client().Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = response.Body.Close() }()
	// The player has enough for now, well past the limit for a conversion.
	time.Sleep(500 * time.Millisecond)
	if n, err := io.Copy(io.Discard, response.Body); err != nil || n != size {
		t.Fatalf("resumed player got %d of %d bytes: %v", n, size, err)
	}
}
