package remote

import (
	"context"
	"time"

	"tailscale.com/tailcfg"
)

// switchTimeout is how long a replaced listener lets running requests finish.
const switchTimeout = 3 * time.Second

func (s *Service) enabled() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.opts.Enabled
}

// HomeAddress reports whether phones on the home network can reach the server.
func (s *Service) HomeAddress() bool { return s.lan.nonLoopback }

// Configure turns remote access on or off, or moves it to another relay,
// while the server runs. Devices away from home are disconnected and open
// tailcat codes end. Pairings stay, but a different relay changes the
// server's tailcat address, so those devices must pair again to find it. It
// fails only while the server stops.
func (s *Service) Configure(_ context.Context, enabled bool, region *tailcfg.DERPRegion) error {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return errClosed
	}
	s.opts.Enabled, s.opts.Region = enabled, region
	s.stopRun() // also gives up a start that still uses the old settings
	s.run, s.stopRun = context.WithCancel(s.life)
	run := s.run
	var codes []*session
	for sess := range s.sessions {
		if sess.lanID == "" {
			codes = append(codes, sess)
		}
	}
	s.mu.Unlock()

	for _, sess := range codes {
		s.endSession(sess)
	}
	s.startMu.Lock()
	s.retire()
	s.startMu.Unlock()
	s.startInBackground(run)
	return nil
}

// retire closes the listener if Configure replaced its settings. The caller
// holds startMu, so the next one starts only after this one is gone: a relay
// never sees the server's key twice, and Close waits for it.
func (s *Service) retire() {
	s.mu.Lock()
	old := s.node
	if s.closed || old == nil || old.run.Err() == nil {
		s.mu.Unlock()
		return // Close takes the listener itself
	}
	s.node = nil
	s.mu.Unlock()
	ctx, cancel := context.WithTimeout(s.life, switchTimeout)
	defer cancel()
	if err := old.close(ctx); err != nil {
		s.log.Debug("remote access stopped with open requests", "error", err)
	}
}

// startInBackground starts tailcat if remote access is on and a device needs
// it. It does nothing once run is over.
func (s *Service) startInBackground(run context.Context) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.opts.Enabled && s.handler != nil && run.Err() == nil {
		s.wg.Go(func() { s.keepStarting(run) })
	}
}
