// Package library indexes and browses local audio files.
package library

import (
	"context"
	"crypto/rand"
	"errors"
	"log/slog"
	"os"
	"sync"
	"sync/atomic"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/library/browse"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// Prober reads audio metadata from a local file.
type Prober interface {
	Check(context.Context) error
	ProbeFile(context.Context, *os.File) (probe.Result, error)
}

type serviceError string

func (e serviceError) Error() string { return string(e) }

const (
	errNotFound                      = browse.ErrNotFound
	errAdminRequired    serviceError = "Starting a scan requires an admin"
	errAdminOnly        serviceError = "Managing library folders requires an admin"
	errScanUnavailable  serviceError = "Library scanner is shutting down"
	errInvalidKind      serviceError = "Library kind must be music or spoken"
	errInvalidCoverSize serviceError = "Size must be at least 1"
	errInvalidPage      serviceError = "Limit must be between 1 and 100 and offset must be nonnegative"
	errInvalidSearch    serviceError = "Search must contain a word and have at most 200 characters"
	recentScanLimit                  = 16
)

// Service owns the local catalog and the single background scan.
type Service struct {
	store    store
	prober   Prober
	workers  int
	analysis chan struct{}
	log      *slog.Logger
	ctx      context.Context
	cancel   context.CancelFunc
	// places lists the folder browser's starting places.
	places               func() []place
	onlyConfiguredPlaces bool
	// deletes lets an app delete the files it imported (see on_device.go). The
	// first scan is already running when it is set.
	deletes atomic.Bool

	// rootsMu guards roots and orders root removal against scan writes.
	rootsMu sync.RWMutex
	roots   []root

	mu     sync.Mutex
	scans  []apigen.LibraryScan
	done   chan struct{}
	rescan bool // roots changed during the running scan
	// running holds the running scan's options; next, a scan to start after it.
	running, next scanOptions
	queuedScan    *apigen.LibraryScan // scan reserved for uploads arriving during a scan

	// Retrying scans that found a root unavailable (see retry.go).
	retry     *time.Timer
	retries   int
	retryBase time.Duration
	interval  time.Duration
	scheduled *time.Timer
}

// New applies the configured roots, keeps roots added from an app and starts a
// background scan when any root exists. The caller must close the service before closing its database.
func New(ctx context.Context, database *db.DB, roots []config.LibraryRoot, prober Prober, workers int, log *slog.Logger) (*Service, error) {
	storage := store{db: database}
	active, err := storage.configure(ctx, roots)
	if err != nil {
		return nil, errors.New("configure library index")
	}
	if workers <= 0 {
		workers = config.DefaultLibraryWorkers
	}
	ctx, cancel := context.WithCancel(ctx)
	s := &Service{
		store: storage, prober: prober, workers: workers, roots: active, log: log, ctx: ctx, cancel: cancel,
		analysis: make(chan struct{}, 1), places: defaultPlaces, retryBase: unavailableRetryBase,
	}
	if len(active) > 0 {
		_, _ = s.startScan(scanOptions{})
	}
	return s, nil
}

// Close cancels a running scan and waits until ctx expires. A scan stalled
// on the filesystem retains its canceled context for any later database work.
func (s *Service) Close(ctx context.Context) error {
	s.cancel()
	s.stopRetry()
	s.SetScanInterval(0)
	s.mu.Lock()
	done := s.done
	s.mu.Unlock()
	if done != nil {
		select {
		case <-done:
		case <-ctx.Done():
			return ctx.Err()
		}
	}
	return nil
}

func (s *Service) startScan(options scanOptions) (apigen.LibraryScan, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.startScanLocked(options)
}

// requestScan starts a scan, or queues one after the running scan so that
// root changes are picked up.
func (s *Service) requestScan() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.done != nil {
		s.rescan = true
		return
	}
	_, _ = s.startScanLocked(scanOptions{})
}

func (s *Service) startScanLocked(options scanOptions) (apigen.LibraryScan, error) {
	if s.ctx.Err() != nil {
		return apigen.LibraryScan{}, errScanUnavailable
	}
	if s.done != nil {
		// A one-file scan cannot stand in for a requested library scan: run that next.
		if s.running.files != nil && options.files == nil {
			s.rescan = true
			s.next.full = s.next.full || options.full
			s.next.acceptLargeRemovals = s.next.acceptLargeRemovals || options.acceptLargeRemovals
		}
		return s.scans[len(s.scans)-1], nil
	}
	s.stopScheduledLocked()
	scan := apigen.LibraryScan{
		Id: rand.Text(), State: apigen.Running, StartedAt: time.Now().UTC(),
		Discovered: new(int), UnavailableRoots: new(int), Full: &options.full, LevelledTracks: new(int),
	}
	if s.queuedScan != nil {
		scan.Id = s.queuedScan.Id
		s.queuedScan = nil
	}
	if len(s.scans) == recentScanLimit {
		s.scans = s.scans[1:]
	}
	s.scans = append(s.scans, scan)
	s.done = make(chan struct{})
	s.running = options
	go s.runScan(scan, options)
	return scan, nil
}

func (s *Service) scanStatus(id string) (apigen.LibraryScan, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.queuedScan != nil && s.queuedScan.Id == id {
		return *s.queuedScan, nil
	}
	for _, scan := range s.scans {
		if scan.Id == id {
			return scan, nil
		}
	}
	return apigen.LibraryScan{}, errNotFound
}

func (s *Service) recordRootError(scan *apigen.LibraryScan, err error, unavailable bool) {
	scan.FailedRoots++
	if unavailable {
		count := *scan.UnavailableRoots + 1
		scan.UnavailableRoots = &count
	}
	s.log.Debug("could not index library root", "error", err)
	s.publishScan(*scan)
}

func (s *Service) publishScan(scan apigen.LibraryScan) {
	s.mu.Lock()
	s.scans[len(s.scans)-1] = scan
	s.mu.Unlock()
}

func (s *Service) runScan(scan apigen.LibraryScan, options scanOptions) {
	s.scanLibrary(s.ctx, options, &scan)
	if s.ctx.Err() != nil {
		scan.State = apigen.Canceled
	} else if scan.FailedRoots > 0 || scan.State == apigen.Failed {
		scan.State = apigen.Failed
	} else {
		scan.State = apigen.Completed
	}
	finished := time.Now().UTC()
	scan.FinishedAt = &finished
	s.log.Info("library scan finished", "scan_id", scan.Id, "state", scan.State,
		"failed_roots", scan.FailedRoots, "skipped", scan.Skipped)
	s.mu.Lock()
	defer s.mu.Unlock()
	s.scans[len(s.scans)-1] = scan
	close(s.done)
	s.done = nil
	if s.rescan {
		next := s.next
		s.rescan, s.next = false, scanOptions{}
		_, _ = s.startScanLocked(next)
		return
	}
	// A one-file scan says nothing about other roots, so it leaves retries alone.
	if options.files == nil {
		s.scheduleRetryLocked(scan)
	}
	s.scheduleNextLocked()
}

func (s *Service) duplicateReport(ctx context.Context, p page) (apigen.DuplicatePage, error) {
	rows, err := s.store.duplicateFiles(ctx, p)
	if err != nil {
		return apigen.DuplicatePage{}, err
	}
	items, next := pageItems(p, rows)
	return apigen.DuplicatePage{Items: items, NextOffset: next}, nil
}
