package remote

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"sync"
	"time"

	"tailscale.com/envknob"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"

	"github.com/tailscale/tailcat"
)

// node is the main tailcat listener. It admits only paired devices.
type node struct {
	ts     *tailcat.Server
	ln     *trackingListener
	http   *http.Server
	addr   string
	region *tailcfg.DERPRegion
	served chan struct{}   // closed when http.Serve returns
	run    context.Context // over once Configure replaced this node's settings
}

var errClosed = fmt.Errorf("%w: it is stopping", ErrUnavailable)

// ensureNode starts the main listener once and returns it.
func (s *Service) ensureNode(ctx context.Context) (*node, error) {
	s.startMu.Lock()
	defer s.startMu.Unlock()
	s.retire()
	s.mu.Lock()
	n, closed, api, enabled, run := s.node, s.closed, s.handler, s.opts.Enabled, s.run
	s.mu.Unlock()
	switch {
	case closed:
		return nil, errClosed
	case !enabled:
		return nil, fmt.Errorf("%w: it is turned off", ErrUnavailable)
	case n != nil:
		return n, nil
	case api == nil:
		return nil, errors.New("remote: Serve has not been called")
	case envknob.Bool("TS_DEBUG_ADDR"):
		// tailcat would log every address, pre-shared key included.
		return nil, fmt.Errorf("%w: unset TS_DEBUG_ADDR, which logs secret tailcat addresses", ErrUnavailable)
	case envknob.String("TS_DEBUG_USE_DERP_ADDR") != "":
		// This upstream debug override can replace the selected relay and
		// allows plaintext DERP. It is incompatible with the server's policy.
		return nil, fmt.Errorf("%w: unset TS_DEBUG_USE_DERP_ADDR, which overrides the configured relay", ErrUnavailable)
	case envknob.Bool("TS_DEBUG_USE_DERP_HTTP"):
		return nil, fmt.Errorf("%w: unset TS_DEBUG_USE_DERP_HTTP, which disables relay TLS", ErrUnavailable)
	}

	// Configure stops a start that still uses the settings from before.
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	defer context.AfterFunc(run, cancel)()

	id, err := s.store.identity(ctx)
	if err != nil {
		return nil, err
	}
	region, err := s.region(ctx, id)
	if err != nil {
		return nil, err
	}
	ts := &tailcat.Server{
		Key:          id.key,
		PresharedKey: id.psk,
		Region:       region,
		Logf:         s.tailcatLogf(),
		AllowClient:  s.allowClient,
	}
	ln, err := ts.Listen(ctx, "tcp", ":80")
	if err != nil {
		_ = ts.Close()
		return nil, fmt.Errorf("%w: %w", ErrUnavailable, err)
	}
	addr := string(ts.TailcatAddr())
	n = &node{ts: ts, ln: newTrackingListener(ln, ts), addr: addr, region: region, served: make(chan struct{}), run: run}
	n.http = &http.Server{
		Handler:           s.authenticate(api, s.tailcatDevice, ""),
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       30 * time.Second,
		IdleTimeout:       2 * time.Minute,
		BaseContext:       func(net.Listener) context.Context { return s.life },
		ConnContext:       withPeerKey,
	}

	s.mu.Lock()
	if run.Err() != nil {
		s.mu.Unlock()
		_ = ts.Close()
		return nil, errClosed
	}
	s.node = n
	s.mu.Unlock()
	go func() {
		defer close(n.served)
		_ = n.http.Serve(n.ln)
	}()
	s.log.Info("remote access started")
	return n, nil
}

func (s *Service) currentNode() *node {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.node == nil || s.node.run.Err() != nil {
		return nil
	}
	return s.node
}

// region returns the relay region for the main node: the configured one,
// else the public region saved at first start, else the nearest public
// region, which it saves. tailcat addresses embed the region's nodes but not
// its ID, so the whole region is kept to keep the address stable.
func (s *Service) region(ctx context.Context, id identity) (*tailcfg.DERPRegion, error) {
	s.mu.Lock()
	configured := s.opts.Region
	s.mu.Unlock()
	switch {
	case configured != nil:
		return configured, nil
	case id.region != nil:
		return id.region, nil
	}
	ci := &tailcat.ConnInfo{RegionID: -1} // -1 picks the nearest region
	if err := ci.Expand(ctx, tailcat.ExpandForServer); err != nil {
		return nil, fmt.Errorf("%w: %w", ErrUnavailable, err)
	}
	if len(ci.Region) == 0 {
		return nil, fmt.Errorf("%w: no relay region", ErrUnavailable)
	}
	if err := s.store.saveRegion(ctx, ci.Region[0]); err != nil {
		return nil, err
	}
	return ci.Region[0], nil
}

func (s *Service) tailcatLogf() func(string, ...any) {
	return func(format string, args ...any) {
		if s.log.Enabled(context.Background(), slog.LevelDebug) {
			s.log.Debug(fmt.Sprintf(format, args...), "component", "tailcat")
		}
	}
}

// allowClient admits keys bound to a device. Tailcat asks again when a
// rejected client retries, so revoked keys stay out.
func (s *Service) allowClient(k key.NodePublic) bool {
	ctx, cancel := context.WithTimeout(s.life, 5*time.Second)
	defer cancel()
	_, err := s.store.deviceByKey(ctx, k)
	return err == nil
}

func (s *Service) tailcatDevice(r *http.Request) (Device, error) {
	k, ok := r.Context().Value(peerKeyContext{}).(key.NodePublic)
	if !ok {
		return Device{}, ErrDeviceNotFound
	}
	return s.store.deviceByKey(r.Context(), k)
}

// disconnectGrace lets the FINs of closed connections reach the device
// before tailcat forgets it and drops its packets.
const disconnectGrace = 2 * time.Second

// disconnect closes k's connections and, shortly after, drops k from
// tailcat unless repaired reports that k was paired again meanwhile. In
// between, new requests fail authentication. With self set, the request
// revoking k came from k, so its connections close after the grace too,
// letting that request's response go out.
func (n *node) disconnect(k key.NodePublic, self bool, repaired func(key.NodePublic) bool) {
	if !self {
		n.ln.closeKey(k)
	}
	time.AfterFunc(disconnectGrace, func() {
		if self {
			n.ln.closeKey(k)
		}
		if !repaired(k) {
			n.ts.DisconnectClient(k)
		}
	})
}

func (n *node) close(ctx context.Context) error {
	err := n.http.Shutdown(ctx)
	if err != nil {
		_ = n.http.Close()
	}
	<-n.served
	return errors.Join(err, n.ts.Close())
}

type peerKeyContext struct{}

// withPeerKey stores the tailcat key of a tracked connection's peer.
func withPeerKey(ctx context.Context, c net.Conn) context.Context {
	if tc, ok := c.(*trackedConn); ok {
		return context.WithValue(ctx, peerKeyContext{}, tc.key)
	}
	return ctx
}

// trackingListener records each accepted connection by peer key, so
// revoking a device can close its open streams.
type trackingListener struct {
	net.Listener
	ts    *tailcat.Server
	mu    sync.Mutex
	conns map[key.NodePublic]map[*trackedConn]struct{}
}

func newTrackingListener(ln net.Listener, ts *tailcat.Server) *trackingListener {
	return &trackingListener{Listener: ln, ts: ts, conns: map[key.NodePublic]map[*trackedConn]struct{}{}}
}

func (l *trackingListener) Accept() (net.Conn, error) {
	for {
		c, err := l.Listener.Accept()
		if err != nil {
			return nil, err
		}
		k, ok := l.ts.PeerKey(c.RemoteAddr())
		if !ok {
			_ = c.Close()
			continue
		}
		tc := &trackedConn{Conn: c, key: k, l: l}
		l.mu.Lock()
		if l.conns[k] == nil {
			l.conns[k] = map[*trackedConn]struct{}{}
		}
		l.conns[k][tc] = struct{}{}
		l.mu.Unlock()
		return tc, nil
	}
}

func (l *trackingListener) closeKey(k key.NodePublic) {
	l.mu.Lock()
	conns := l.conns[k]
	delete(l.conns, k)
	l.mu.Unlock()
	for c := range conns {
		_ = c.Conn.Close()
	}
}

type trackedConn struct {
	net.Conn
	key  key.NodePublic
	l    *trackingListener
	once sync.Once
}

func (c *trackedConn) Close() error {
	c.once.Do(func() {
		c.l.mu.Lock()
		if set := c.l.conns[c.key]; set != nil {
			delete(set, c)
			if len(set) == 0 {
				delete(c.l.conns, c.key)
			}
		}
		c.l.mu.Unlock()
	})
	return c.Conn.Close()
}
