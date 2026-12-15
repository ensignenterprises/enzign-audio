package library

import "time"

// SetScanInterval sets the idle time between scans. The first root added
// by an app triggers a scan even if the server started without any roots.
func (s *Service) SetScanInterval(interval time.Duration) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.stopScheduledLocked()
	s.interval = interval
	s.scheduleNextLocked()
}

func (s *Service) stopScheduledLocked() {
	if s.scheduled != nil {
		s.scheduled.Stop()
		s.scheduled = nil
	}
}

// Caller holds mu. A scan started by another trigger replaces the timer.
// A pending unavailable-root retry takes precedence over periodic work.
func (s *Service) scheduleNextLocked() {
	if s.interval <= 0 || s.ctx.Err() != nil || s.done != nil || s.retry != nil || len(s.scans) == 0 {
		return
	}
	var timer *time.Timer
	timer = time.AfterFunc(s.interval, func() {
		// Do not take rootsMu while holding mu. Folder edits may request a scan.
		haveRoots := len(s.rootList()) > 0
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.scheduled != timer {
			return
		}
		s.scheduled = nil
		if haveRoots {
			_, _ = s.startScanLocked(scanOptions{})
		}
	})
	s.scheduled = timer
}
