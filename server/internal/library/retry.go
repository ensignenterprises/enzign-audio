package library

import (
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

// A root can be missing when the server starts before the storage holding it
// is mounted, as when a NAS boots. Scans that find an unavailable root are
// retried with a growing delay, so the library appears once the storage
// does, and stop after unavailableRetries attempts so a root that is gone
// for good isn't walked forever.
const (
	unavailableRetryBase = 30 * time.Second
	unavailableRetryMax  = 10 * time.Minute
	unavailableRetries   = 8
)

// scheduleRetryLocked arranges another scan after one that finished with
// unavailable roots, and resets the backoff after one that found them all.
// Call it with s.mu held.
func (s *Service) scheduleRetryLocked(scan apigen.LibraryScan) {
	if s.retry != nil {
		s.retry.Stop()
		s.retry = nil
	}
	if scan.UnavailableRoots == nil || *scan.UnavailableRoots == 0 || scan.State == apigen.Canceled {
		s.retries = 0
		return
	}
	if s.retries >= unavailableRetries || s.ctx.Err() != nil {
		return
	}
	delay := s.retryBase << s.retries
	if delay <= 0 || delay > unavailableRetryMax {
		delay = unavailableRetryMax
	}
	s.retries++
	s.log.Info("library folder unavailable; scanning again later", "retry", delay, "attempt", s.retries)
	s.retry = time.AfterFunc(delay, s.requestScan)
}

func (s *Service) stopRetry() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.retry != nil {
		s.retry.Stop()
		s.retry = nil
	}
}
