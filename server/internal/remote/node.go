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

	"tailscale.com/tailcfg"
	"tailscale.com/types/key"

	"github.com/tailscale/tailcat"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// node is the main tailcat listener. It admits only paired devices.
type node struct {
	ts       *tailcat.Server
	ln       *trackingListener
	http     *http.Server
	addr     string
	regionID tailcfg.DERPRegionID
	served   chan struct{} // closed when http.Serve returns
}

var errClosed = fmt.Errorf("%w: the server is shutting down", ErrUnavailable)

// ensureNode starts the main listener once and returns it.
func (s *Service) ensureNode(ctx context.Context) (*node, error) {
	s.startMu.Lock()
	defer s.startMu.Unlock()
	s.mu.Lock()
	n, closed, api := s.node, s.closed, s.handler
	s.mu.Unlock()
	switch {
	case closed:
		return nil, errClosed
	case n != nil:
		return n, nil
	case api == nil:
		return nil, errors.New("remote: Serve has not been called")
	}

	id, err := s.store.identity(ctx)
	if err != nil {
		return nil, err
	}
	ts := &tailcat.Server{
		Key:          id.key,
		PresharedKey: id.psk,
		Region:       s.opts.Region,
		RegionID:     id.regionID,
		Logf:         s.tailcatLogf(),
		AllowClient:  s.allowClient,
	}
	ln, err := ts.Listen(ctx, "tcp", ":80")
	if err != nil {
		_ = ts.Close()
		return nil, fmt.Errorf("%w: %w", ErrUnavailable, err)
	}
	addr := string(ts.TailcatAddr())
	n = &node{ts: ts, ln: newTrackingListener(ln, ts), addr: addr, regionID: regionOf(addr), served: make(chan struct{})}
	if s.opts.Region == nil && id.regionID == 0 && n.regionID != 0 {
		if err := s.store.saveRegion(ctx, n.regionID); err != nil {
			_ = ts.Close()
			return nil, err
		}
	}
	n.http = &http.Server{
		Handler:           s.authenticate(api),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       2 * time.Minute,
		BaseContext:       func(net.Listener) context.Context { return s.life },
		ConnContext:       withPeerKey,
	}

	s.mu.Lock()
	if s.closed {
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
	return s.node
}

// regionOf returns the relay region embedded in a tailcat address.
func regionOf(addr string) tailcfg.DERPRegionID {
	ci, err := tailcat.ParseAddr(tailcat.Addr(addr))
	if err != nil {
		return 0
	}
	if len(ci.Region) > 0 {
		return ci.Region[0].RegionID
	}
	return ci.RegionID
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

const deviceNotPairedType = "https://github.com/ensignenterprises/enzign-audio/problems/device-not-paired"

// authenticate checks every request against the device table, so a device
// removed while connected loses access on its next request.
func (s *Service) authenticate(api http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ctx := r.Context()
		dev, err := Device{}, error(ErrDeviceNotFound)
		if k, ok := ctx.Value(peerKeyContext{}).(key.NodePublic); ok {
			dev, err = s.store.deviceByKey(ctx, k)
		}
		admin := false
		if err == nil {
			admin, err = s.profiles.IsAdmin(ctx, dev.ProfileID)
		}
		if errors.Is(err, ErrDeviceNotFound) || errors.Is(err, ErrProfileNotFound) {
			w.Header().Set("Connection", "close")
			httpx.WriteProblem(w, httpx.NewProblem(http.StatusUnauthorized, deviceNotPairedType, "Device not paired"))
			return
		}
		if err != nil {
			httpx.InternalError(w, r, err)
			return
		}
		ctx = caller.With(ctx, caller.Caller{Kind: caller.Device, DeviceID: dev.ID, ProfileID: dev.ProfileID, Admin: admin})
		api.ServeHTTP(w, r.WithContext(ctx))
	})
}

// disconnectGrace lets the FINs of closed connections reach the device
// before tailcat forgets it and drops its packets.
const disconnectGrace = 2 * time.Second

// disconnect closes k's connections now and drops k from tailcat shortly
// after. In between, new requests fail authentication.
func (n *node) disconnect(k key.NodePublic) {
	n.ln.closeKey(k)
	time.AfterFunc(disconnectGrace, func() { n.ts.DisconnectClient(k) })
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
