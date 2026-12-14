package bridge

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"tailscale.com/envknob"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"

	"github.com/tailscale/tailcat"
)

// seen is what the stand-in server reports about a request it received.
type seen struct {
	Path, RawPath, Query, Host, Forwarded, XFF string
}

var media = bytes.Repeat([]byte("enzign-audio synthetic media "), 4096)

// lossless stands in for a lossless file: 16 MiB of incompressible bytes,
// about 15 seconds of 24-bit/192 kHz stereo PCM or 95 of CD audio.
var lossless = func() []byte {
	b := make([]byte, 16<<20)
	for i := range b {
		b[i] = byte(i*7919 + i>>8) // deterministic and not trivially compressible
	}
	return b
}()

// startServer runs a stand-in Enzign Audio server on a tailcat listener
// that admits only allowed. It counts the requests it receives.
func startServer(t *testing.T, allowed key.NodePublic) (tailcat.Addr, *atomic.Int32) {
	t.Helper()
	ts := &tailcat.Server{
		Key:         key.NewNode(),
		Region:      startRelay(t),
		Logf:        logger.Discard,
		AllowClient: func(k key.NodePublic) bool { return k == allowed },
	}
	t.Cleanup(func() { _ = ts.Close() })
	ln, err := ts.Listen(t.Context(), "tcp", ":80")
	if err != nil {
		t.Fatal(err)
	}
	var count atomic.Int32
	mux := http.NewServeMux()
	mux.HandleFunc("/path", func(w http.ResponseWriter, r *http.Request) {
		// How this peer's packets currently travel: a direct UDP endpoint, or none.
		remote, _ := net.ResolveTCPAddr("tcp", r.RemoteAddr)
		k, ok := ts.PeerKey(remote)
		peer, found := ts.Status().Peer[k]
		if !ok || !found {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		_, _ = io.WriteString(w, peer.CurAddr)
	})
	mux.HandleFunc("/api/v1/media/lossless", func(w http.ResponseWriter, r *http.Request) {
		http.ServeContent(w, r, "", time.Unix(0, 0), bytes.NewReader(lossless))
	})
	mux.HandleFunc("/api/v1/media/", func(w http.ResponseWriter, r *http.Request) {
		count.Add(1)
		http.ServeContent(w, r, "", time.Unix(0, 0), bytes.NewReader(media))
	})
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		count.Add(1)
		_ = json.NewEncoder(w).Encode(seen{
			Path: r.URL.Path, RawPath: r.URL.RawPath, Query: r.URL.RawQuery, Host: r.Host,
			Forwarded: r.Header.Get("Forwarded"), XFF: r.Header.Get("X-Forwarded-For"),
		})
	})
	srv := &http.Server{Handler: mux, ReadHeaderTimeout: 10 * time.Second}
	go func() { _ = srv.Serve(ln) }()
	t.Cleanup(func() { _ = srv.Close() })
	return ts.TailcatAddr(), &count
}

func startBridge(t *testing.T, addr tailcat.Addr, k key.NodePrivate) *Bridge {
	t.Helper()
	b, err := Start(addr, k, Options{AllowInsecureRelay: true})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = b.Close() })
	return b
}

// do sends req and returns the status code and body.
func do(t *testing.T, req *http.Request) (int, []byte) {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
	defer cancel()
	resp, err := http.DefaultClient.Do(req.WithContext(ctx))
	if err != nil {
		t.Fatalf("%s %s: %v", req.Method, req.URL, err)
	}
	defer func() { _ = resp.Body.Close() }()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	return resp.StatusCode, body
}

func get(t *testing.T, url string, header ...string) (int, []byte) {
	t.Helper()
	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		t.Fatal(err)
	}
	for i := 0; i+1 < len(header); i += 2 {
		req.Header.Set(header[i], header[i+1])
	}
	return do(t, req)
}

func TestBridgeForwardsRequestsUnderItsPrefix(t *testing.T) {
	phone := key.NewNode()
	addr, _ := startServer(t, phone.Public())
	b := startBridge(t, addr, phone)
	base := b.BaseURL()
	if !strings.HasPrefix(base, "http://127.0.0.1:") || !strings.HasSuffix(base, "/") {
		t.Fatalf("BaseURL = %q", base)
	}

	status, body := get(t, base+"api/v1/library/a%2Fb?q=caf%C3%A9&limit=5",
		"X-Forwarded-For", "203.0.113.9", "Forwarded", "for=203.0.113.9")
	if status != http.StatusOK {
		t.Fatalf("status %d", status)
	}
	var got seen
	if err := json.Unmarshal(body, &got); err != nil {
		t.Fatal(err)
	}
	want := seen{Path: "/api/v1/library/a/b", RawPath: "/api/v1/library/a%2Fb", Query: "q=caf%C3%A9&limit=5", Host: "server"}
	if got != want {
		t.Fatalf("server saw %+v, want %+v", got, want)
	}

	// Playback: the whole file, then a seek.
	status, body = get(t, base+"api/v1/media/track")
	if status != http.StatusOK || !bytes.Equal(body, media) {
		t.Fatalf("media: status %d, %d bytes", status, len(body))
	}
	status, body = get(t, base+"api/v1/media/track", "Range", "bytes=1000-1999")
	if status != http.StatusPartialContent || !bytes.Equal(body, media[1000:2000]) {
		t.Fatalf("seek: status %d, %d bytes", status, len(body))
	}
}

func TestBridgeRejectsOtherCallersWithoutUsingTheTunnel(t *testing.T) {
	phone := key.NewNode()
	addr, count := startServer(t, phone.Public())
	b := startBridge(t, addr, phone)
	base := b.BaseURL()
	origin := strings.TrimSuffix(base[:strings.LastIndex(strings.TrimSuffix(base, "/"), "/")], "/")
	other := startBridge(t, addr, phone)

	for name, url := range map[string]string{
		"no prefix":          origin + "/api/v1/system/health",
		"another prefix":     origin + other.BaseURL()[len(origin):] + "api/v1/system/health",
		"prefix only":        base,
		"double slash":       base + "/api/v1/system/health",
		"truncated prefix":   base[:len(base)-2] + "/api/v1/system/health",
		"prefix as a suffix": origin + "/x" + base[len(origin):] + "api",
	} {
		if status, _ := get(t, url); status != http.StatusNotFound {
			t.Errorf("%s: status %d, want 404", name, status)
		}
	}

	// A web page that rebinds its own name to 127.0.0.1 sends its own Host.
	req, err := http.NewRequest(http.MethodGet, base+"api/v1/system/health", nil)
	if err != nil {
		t.Fatal(err)
	}
	req.Host = "attacker.example"
	if status, _ := do(t, req); status != http.StatusNotFound {
		t.Errorf("foreign Host: status %d, want 404", status)
	}
	if n := count.Load(); n != 0 {
		t.Fatalf("server received %d rejected requests", n)
	}
}

func TestBridgeWithUnpairedKeyGetsNoResponse(t *testing.T) {
	addr, count := startServer(t, key.NewNode().Public())
	b := startBridge(t, addr, key.NewNode())
	ctx, cancel := context.WithTimeout(t.Context(), 4*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, b.BaseURL()+"api/v1/system/health", nil)
	if err != nil {
		t.Fatal(err)
	}
	resp, err := http.DefaultClient.Do(req)
	if err == nil {
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusBadGateway {
			t.Fatalf("status %d, want an error or 502", resp.StatusCode)
		}
	}
	if n := count.Load(); n != 0 {
		t.Fatalf("server answered an unpaired key %d times", n)
	}
}

func TestCloseStopsTheBridge(t *testing.T) {
	phone := key.NewNode()
	addr, _ := startServer(t, phone.Public())
	b := startBridge(t, addr, phone)
	if status, _ := get(t, b.BaseURL()+"api/v1/system/health"); status != http.StatusOK {
		t.Fatalf("status %d", status)
	}
	host := strings.TrimPrefix(b.BaseURL(), "http://")
	host = host[:strings.IndexByte(host, '/')]
	if err := b.Close(); err != nil {
		t.Fatal(err)
	}
	if err := b.Close(); err != nil {
		t.Fatalf("second Close: %v", err)
	}
	if c, err := net.DialTimeout("tcp", host, time.Second); err == nil {
		_ = c.Close()
		t.Fatal("bridge still listening after Close")
	}
}

func TestAddressAndKeyValidation(t *testing.T) {
	for _, bad := range []string{"", "https://192.168.1.10:8090", "tcnotanaddress", strings.Repeat("x", 300)} {
		if _, err := ParseAddress(bad, Options{}); err == nil {
			t.Errorf("ParseAddress(%q) succeeded", bad)
		}
	}
	text := NewKey()
	k, err := ParseKey(text)
	if err != nil {
		t.Fatal(err)
	}
	if again, _ := k.MarshalText(); string(again) != text {
		t.Fatal("key text does not round-trip")
	}
	for _, bad := range []string{"", "privkey:", "nodekey:" + strings.Repeat("0", 64), "privkey:" + strings.Repeat("0", 64)} {
		if _, err := ParseKey(bad); err == nil {
			t.Errorf("ParseKey(%q) succeeded", bad)
		}
	}
	if _, err := Start("tcbad", key.NewNode(), Options{}); err == nil {
		t.Fatal("Start accepted an invalid address")
	}
	// The test relay skips TLS verification, which production refuses.
	addr, _ := startServer(t, key.NewNode().Public())
	if _, err := ParseAddress(string(addr), Options{}); err == nil || !strings.Contains(err.Error(), "TLS") {
		t.Fatalf("ParseAddress accepted an insecure relay: %v", err)
	}
	if _, err := Start(addr, key.NewNode(), Options{}); err == nil {
		t.Fatal("Start accepted an insecure relay")
	}
	if _, err := ParseAddress(string(addr), Options{AllowInsecureRelay: true}); err != nil {
		t.Fatal(err)
	}
}

// Bitrates of the lossless formats the server streams unchanged.
const (
	cdBitsPerSecond     = 44_100 * 16 * 2  // 1.41 Mb/s
	hiResBitsPerSecond  = 192_000 * 24 * 2 // 9.22 Mb/s
	minRealtimeHeadroom = 2
)

// With UDP disabled, every packet crosses the (loopback) DERP relay. A
// lossless file must still stream faster than it plays, and seek. This
// measures the bridge and relay software path, not internet bandwidth.
func TestLosslessStreamsOverTheRelayPath(t *testing.T) {
	envknob.Setenv("TS_DEBUG_ALWAYS_USE_DERP", "true")
	t.Cleanup(func() { envknob.Setenv("TS_DEBUG_ALWAYS_USE_DERP", "") })
	phone := key.NewNode()
	addr, _ := startServer(t, phone.Public())
	b := startBridge(t, addr, phone)

	start := time.Now()
	status, body := get(t, b.BaseURL()+"api/v1/media/lossless")
	elapsed := time.Since(start)
	if status != http.StatusOK || !bytes.Equal(body, lossless) {
		t.Fatalf("lossless over relay: status %d, %d of %d bytes", status, len(body), len(lossless))
	}
	if status, path := get(t, b.BaseURL()+"path"); status != http.StatusOK || len(path) != 0 {
		t.Fatalf("path = %d %q, want the relay (no direct endpoint)", status, path)
	}
	bps := float64(len(lossless)*8) / elapsed.Seconds()
	t.Logf("relay path: %.0f Mb/s, %.1fx CD, %.1fx 24-bit/192 kHz", bps/1e6, bps/cdBitsPerSecond, bps/hiResBitsPerSecond)
	if bps < minRealtimeHeadroom*cdBitsPerSecond {
		t.Fatalf("relay path streamed %.1f Mb/s, below %dx CD audio", bps/1e6, minRealtimeHeadroom)
	}
	for _, offset := range []int{len(lossless) / 2, len(lossless) - 65536, 4096} {
		status, part := get(t, b.BaseURL()+"api/v1/media/lossless", "Range", fmt.Sprintf("bytes=%d-%d", offset, offset+65535))
		if status != http.StatusPartialContent || !bytes.Equal(part, lossless[offset:offset+65536]) {
			t.Fatalf("seek to %d over relay: status %d, %d bytes", offset, status, len(part))
		}
	}
}

// A server restart (an update or a reboot) must not strand a phone that is
// away: the same bridge reaches the restarted server at the same address.
func TestBridgeReconnectsAfterServerRestart(t *testing.T) {
	phone := key.NewNode()
	serverKey, psk, region := key.NewNode(), tailcat.NewPresharedKey(), startRelay(t)
	serve := func() (*tailcat.Server, *http.Server) {
		ts := &tailcat.Server{Key: serverKey, PresharedKey: psk, Region: region, Logf: logger.Discard,
			AllowClient: func(k key.NodePublic) bool { return k == phone.Public() }}
		ln, err := ts.Listen(t.Context(), "tcp", ":80")
		if err != nil {
			t.Fatal(err)
		}
		srv := &http.Server{ReadHeaderTimeout: 10 * time.Second, Handler: http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
			_, _ = io.WriteString(w, "ok")
		})}
		go func() { _ = srv.Serve(ln) }()
		return ts, srv
	}
	ts, srv := serve()
	b := startBridge(t, ts.TailcatAddr(), phone)
	if status, _ := get(t, b.BaseURL()+"api/v1/system/health"); status != http.StatusOK {
		t.Fatalf("before restart: status %d", status)
	}
	_ = srv.Close()
	_ = ts.Close()

	ts, srv = serve()
	t.Cleanup(func() {
		_ = srv.Close()
		_ = ts.Close()
	})
	deadline := time.Now().Add(45 * time.Second)
	for {
		ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
		req, _ := http.NewRequestWithContext(ctx, http.MethodGet, b.BaseURL()+"api/v1/system/health", nil)
		resp, err := http.DefaultClient.Do(req)
		cancel()
		if err == nil {
			_ = resp.Body.Close()
			if resp.StatusCode == http.StatusOK {
				return
			}
		}
		if time.Now().After(deadline) {
			t.Fatalf("bridge never reached the restarted server (last: %v)", err)
		}
		time.Sleep(time.Second)
	}
}
