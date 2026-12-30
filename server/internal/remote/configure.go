package remote

import (
	"context"
	"errors"
	"time"

	"tailscale.com/tailcfg"
)

// switchTimeout is how long Configure lets running requests finish.
const switchTimeout = 3 * time.Second

func (s *Service) enabled() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.opts.Enabled
}

// Configure turns remote access on or off, or moves it to another relay,
// while the server runs. Devices away from home are disconnected and open
// tailcat codes end. Pairings stay, but a different relay changes the
// server's tailcat address, so those devices must pair again to find it.
func (s *Service) Configure(ctx context.Context, enabled bool, region *tailcfg.DERPRegion) error {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return errClosed
	}
	s.opts.Enabled, s.opts.Region = enabled, region
	s.stopRun()
	s.run, s.stopRun = context.WithCancel(s.life)
	run, old := s.run, s.node
	s.node = nil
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
	var err error
	if old != nil {
		// The old listener stops first, so that a relay never sees this
		// server's key twice.
		closing, cancel := context.WithTimeout(s.life, switchTimeout)
		defer cancel()
		if err = old.close(closing); errors.Is(err, context.DeadlineExceeded) {
			err = nil // it closed the remaining connections
		}
	}
	return errors.Join(err, s.startIfPaired(ctx, run))
}
