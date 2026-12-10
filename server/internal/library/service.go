// Package library indexes and browses local audio files.
package library

import (
	"context"
	"crypto/rand"
	"errors"
	"io/fs"
	"log/slog"
	"os"
	"sync"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// Prober reads audio metadata from a local file.
type Prober interface {
	ProbeFile(context.Context, *os.File) (probe.Result, error)
}

type serviceError string

func (e serviceError) Error() string { return string(e) }

const (
	errNotFound        serviceError = "Library item not found"
	errScanUnavailable serviceError = "Library scanner is shutting down"
	errInvalidPage     serviceError = "Limit must be between 1 and 100 and offset must be nonnegative"
	errInvalidSearch   serviceError = "Search must contain a word and have at most 200 characters"
	recentScanLimit                 = 16
)

// Service owns the local catalog and the single background scan.
type Service struct {
	rootIdentity func(*os.Root, fs.FileInfo) (string, error)
	store        store
	prober       Prober
	workers      int
	roots        []root
	log          *slog.Logger
	ctx          context.Context
	cancel       context.CancelFunc

	mu    sync.Mutex
	scans []apigen.LibraryScan
	done  chan struct{}
}

// New applies the configured roots and starts a background scan when a root
// is configured. The caller must close the service before closing its database.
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
	s := &Service{rootIdentity: rootIdentity, store: storage, prober: prober, workers: workers, roots: active, log: log, ctx: ctx, cancel: cancel}
	if len(active) > 0 {
		_, _ = s.startScan(scanOptions{})
	}
	return s, nil
}

// Close cancels a running scan and waits until ctx expires. A scan stalled
// on the filesystem retains its canceled context for any later database work.
func (s *Service) Close(ctx context.Context) error {
	s.cancel()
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
	if s.ctx.Err() != nil {
		return apigen.LibraryScan{}, errScanUnavailable
	}
	if s.done != nil {
		return s.scans[len(s.scans)-1], nil
	}
	scan := apigen.LibraryScan{
		Id: rand.Text(), State: apigen.Running, StartedAt: time.Now().UTC(),
		Discovered: new(int), UnavailableRoots: new(int),
	}
	if len(s.scans) == recentScanLimit {
		s.scans = s.scans[1:]
	}
	s.scans = append(s.scans, scan)
	s.done = make(chan struct{})
	go s.runScan(scan, options)
	return scan, nil
}

func (s *Service) scanStatus(id string) (apigen.LibraryScan, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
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
}
