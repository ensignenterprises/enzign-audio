// Package bridge exposes an Enzign Audio server's tailcat address as a
// loopback HTTP origin, so platform HTTP stacks and media players can use
// ordinary URLs (ADR 0006, ADR 0015).
//
// The loopback origin is reachable by every process on the device, so each
// bridge serves only paths under a random 256-bit prefix and only for the
// Host it listens on. Requests outside it get 404 and never reach the tunnel.
package bridge

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"strings"
	"sync"
	"time"

	"tailscale.com/types/key"
	"tailscale.com/types/logger"

	"github.com/tailscale/tailcat"
)

// serverPort is the tailcat port the Enzign Audio server's listeners use.
const serverPort = 80

// dialTimeout bounds opening a stream through the tunnel. A server that
// restarted ignores the old tunnel, so a dial hangs until this passes.
const dialTimeout = 15 * time.Second

// Bridge forwards loopback HTTP requests to one tailcat server.
type Bridge struct {
	addr tailcat.Addr
	key  key.NodePrivate

	mu     sync.Mutex
	client *tailcat.Client // replaced after a tunnel failure; nil once closed

	ln     net.Listener
	srv    *http.Server
	proxy  *httputil.ReverseProxy
	host   string // listener host:port, the only accepted Host header
	secret string // first path segment
	served chan struct{}

	closeOnce sync.Once
	closeErr  error
}

// Options tune the bridge. The zero value is the production setting.
type Options struct {
	// AllowInsecureRelay accepts relay nodes that skip TLS verification.
	// Only tests with a loopback relay set it.
	AllowInsecureRelay bool
}

// maxAddressLen bounds what a pasted or scanned address may cost to parse.
const maxAddressLen = 4096

// ParseAddress checks that addr is a tailcat address with a server key that
// embeds its relay nodes, so connecting never needs a relay map from the
// internet, and that no relay node skips TLS verification.
func ParseAddress(addr string, opts Options) (tailcat.Addr, error) {
	if len(addr) > maxAddressLen {
		return "", errors.New("bridge: tailcat address is too long")
	}
	a := tailcat.Addr(strings.TrimSpace(addr))
	ci, err := tailcat.ParseAddr(a)
	if err != nil {
		return "", fmt.Errorf("bridge: invalid tailcat address: %w", err)
	}
	if ci.ServerPublic.IsZero() || len(ci.Region) == 0 {
		return "", errors.New("bridge: tailcat address has no server key or relay")
	}
	for _, region := range ci.Region {
		if region == nil || len(region.Nodes) == 0 {
			return "", errors.New("bridge: tailcat address has an empty relay region")
		}
		for _, node := range region.Nodes {
			if node == nil || node.HostName == "" {
				return "", errors.New("bridge: tailcat address has a relay without a host")
			}
			if node.InsecureForTests && !opts.AllowInsecureRelay {
				return "", errors.New("bridge: tailcat address has a relay without TLS verification")
			}
		}
	}
	return a, nil
}

// NewKey returns a new device key in its text form.
func NewKey() string {
	text, err := key.NewNode().MarshalText()
	if err != nil {
		panic(err) // MarshalText of a node key cannot fail
	}
	return string(text)
}

// ParseKey parses a device key from its text form.
func ParseKey(text string) (key.NodePrivate, error) {
	var k key.NodePrivate
	if err := k.UnmarshalText([]byte(text)); err != nil || k.IsZero() {
		return key.NodePrivate{}, errors.New("bridge: invalid device key")
	}
	return k, nil
}

// Start listens on an ephemeral loopback port and forwards requests under
// [Bridge.BaseURL] to addr, authenticating the tunnel as k. The tunnel comes
// up on the first request.
func Start(addr tailcat.Addr, k key.NodePrivate, opts Options) (*Bridge, error) {
	if k.IsZero() {
		return nil, errors.New("bridge: missing device key")
	}
	if _, err := ParseAddress(string(addr), opts); err != nil {
		return nil, err
	}
	secret, err := newSecret()
	if err != nil {
		return nil, err
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, fmt.Errorf("bridge: listen: %w", err)
	}
	b := &Bridge{
		addr:   addr,
		key:    k,
		client: newClient(addr, k),
		ln:     ln,
		host:   ln.Addr().String(),
		secret: secret,
		served: make(chan struct{}),
	}
	b.proxy = &httputil.ReverseProxy{
		Rewrite:       b.rewrite,
		Transport:     b.newTransport(),
		FlushInterval: -1, // live transcodes stream without buffering
		ErrorLog:      logger.StdLogger(logger.Discard),
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, _ error) {
			// The tunnel failed rather than the caller giving up, as after a
			// server restart: start the next request on a fresh tunnel.
			if r.Context().Err() == nil {
				b.renew(nil)
			}
			w.WriteHeader(http.StatusBadGateway)
		},
	}
	b.srv = &http.Server{
		Handler:           http.HandlerFunc(b.serve),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       2 * time.Minute,
		ErrorLog:          logger.StdLogger(logger.Discard),
	}
	go func() {
		defer close(b.served)
		_ = b.srv.Serve(ln)
	}()
	return b, nil
}

// BaseURL is the loopback origin and secret prefix, ending in a slash.
// Append the server-relative path without its leading slash.
func (b *Bridge) BaseURL() string {
	return "http://" + b.host + "/" + b.secret + "/"
}

// Close stops the listener, cancels forwarded requests and closes the tunnel.
func (b *Bridge) Close() error {
	b.closeOnce.Do(func() {
		err := b.srv.Close()
		<-b.served
		if t, ok := b.proxy.Transport.(*http.Transport); ok {
			t.CloseIdleConnections()
		}
		b.mu.Lock()
		c := b.client
		b.client = nil
		b.mu.Unlock()
		if c != nil {
			err = errors.Join(err, c.Close())
		}
		b.closeErr = err
	})
	return b.closeErr
}

func (b *Bridge) serve(w http.ResponseWriter, r *http.Request) {
	if _, ok := b.forwardPath(r); !ok {
		http.NotFound(w, r)
		return
	}
	b.proxy.ServeHTTP(w, r)
}

// forwardPath checks the Host (against DNS rebinding from a browser on the
// device) and the secret prefix, in constant time, and returns the escaped
// server path after the prefix.
func (b *Bridge) forwardPath(r *http.Request) (string, bool) {
	if r.Host != b.host {
		return "", false
	}
	segment, rest, _ := strings.Cut(strings.TrimPrefix(r.URL.EscapedPath(), "/"), "/")
	ok := subtle.ConstantTimeCompare([]byte(segment), []byte(b.secret)) == 1
	if !ok || rest == "" || strings.HasPrefix(rest, "/") {
		return "", false
	}
	return "/" + rest, true
}

func (b *Bridge) rewrite(pr *httputil.ProxyRequest) {
	escaped, _ := b.forwardPath(pr.In)
	path, err := url.PathUnescape(escaped)
	if err != nil {
		path = escaped // EscapedPath came from a parsed URL, so this is unreachable
	}
	pr.Out.URL.Scheme = "http"
	pr.Out.URL.Host = "server"
	pr.Out.URL.Path = path
	pr.Out.URL.RawPath = escaped
	pr.Out.Host = "server"
	// Forwarding headers would only describe the loopback hop.
	for _, h := range []string{"Forwarded", "X-Forwarded-For", "X-Forwarded-Host", "X-Forwarded-Proto"} {
		pr.Out.Header.Del(h)
	}
}

func newClient(addr tailcat.Addr, k key.NodePrivate) *tailcat.Client {
	return &tailcat.Client{Server: addr, Key: k, Logf: logger.Discard}
}

// current returns the tunnel client, or nil once the bridge is closed.
func (b *Bridge) current() *tailcat.Client {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.client
}

// renew replaces failed (or, if nil, the current client) with a fresh
// client for the same address and key. A tailcat client announces itself to
// the server only once, so after the server restarts only a new client can
// reconnect. Pooled connections through the old tunnel are dropped.
func (b *Bridge) renew(failed *tailcat.Client) {
	b.mu.Lock()
	old := b.client
	if old == nil || failed != nil && failed != old {
		b.mu.Unlock()
		return
	}
	b.client = newClient(b.addr, b.key)
	b.mu.Unlock()
	if t, ok := b.proxy.Transport.(*http.Transport); ok {
		t.CloseIdleConnections()
	}
	go func() { _ = old.Close() }() // in-flight streams on it end with an error
}

func (b *Bridge) newTransport() *http.Transport {
	return &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			c := b.current()
			if c == nil {
				return nil, net.ErrClosed
			}
			dialCtx, cancel := context.WithTimeout(ctx, dialTimeout)
			defer cancel()
			conn, err := c.DialTCPPort(dialCtx, serverPort)
			if err != nil && ctx.Err() == nil {
				b.renew(c)
			}
			return conn, err
		},
		Proxy:               nil,
		MaxIdleConnsPerHost: 4,
		IdleConnTimeout:     90 * time.Second,
	}
}

func newSecret() (string, error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", fmt.Errorf("bridge: random: %w", err)
	}
	return base64.RawURLEncoding.EncodeToString(b), nil
}
