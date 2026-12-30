// Package setup lets the person at the server's PC set it up and look after
// it: a page on loopback, the settings it changes, and backups (ADR 0030).
package setup

import (
	"context"
	"log/slog"
	"net/http"
	"path/filepath"
	"sync"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Error is a client-safe setup failure.
type Error string

func (e Error) Error() string { return string(e) }

const (
	errLocalOnly   Error = "Only the PC the server runs on can do this"
	errFixed       Error = "This setting is set in the server's start-up settings. Change it there"
	errRelay       Error = "The relay needs a name such as relay.example.com, and ports from 1 to 65535"
	errFolder      Error = "The server can't open this folder"
	errBackingUp   Error = "A backup is already running"
	errUnavailable Error = "The setup page can't start"
)

// Settings are what the page can change.
type Settings struct {
	AwayFromHome  bool
	Relay         config.Relay
	MemberUploads bool
	EbookFolder   string
	KeepAwake     bool
	Finished      bool
}

// Library is what the page shows and checks about the library.
type Library interface {
	Summary(ctx context.Context) (tracks int, scanning bool, err error)
	ReadableFolder(path string) (resolved string, ok bool)
	SuggestedMusic() string
}

// Service holds the settings and the setup page.
type Service struct {
	store   store
	dataDir string
	start   Settings // from flags, variables and defaults
	fixed   config.Fixed
	log     *slog.Logger
	page    *page
	backup  sync.Mutex

	library      Library
	apply        func(ctx context.Context, from, to Settings) error
	canKeepAwake bool

	changing sync.Mutex // one change is saved and applied at a time
	mu       sync.Mutex
	saved    saved
}

// Open reads the saved settings. Call Connect before serving requests.
func Open(ctx context.Context, database *db.DB, cfg config.Config, log *slog.Logger) (*Service, error) {
	s := &Service{
		store: store{db: database}, dataDir: cfg.DataDir, fixed: cfg.Fixed, log: log, page: newPage(log),
		start: Settings{
			AwayFromHome: cfg.Remote, Relay: cfg.Relay, MemberUploads: cfg.MemberUploads, EbookFolder: cfg.EbookDir,
		},
	}
	var err error
	s.saved, err = s.store.load(ctx)
	return s, err
}

// Connect gives the page the rest of the server. apply puts changed settings
// into effect.
func (s *Service) Connect(library Library, canKeepAwake bool, apply func(ctx context.Context, from, to Settings) error, api http.Handler) {
	s.library, s.canKeepAwake, s.apply = library, canKeepAwake, apply
	s.page.api = api
}

// Close stops the setup page.
func (s *Service) Close() { s.page.close() }

// Settings returns the settings in use. A start-up flag or variable wins over
// a saved setting.
func (s *Service) Settings() Settings {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.merge(s.saved)
}

func (s *Service) merge(v saved) Settings {
	out := s.start
	set(&out.AwayFromHome, v.AwayFromHome, s.fixed.Remote)
	set(&out.Relay, v.Relay, s.fixed.Relay)
	set(&out.MemberUploads, v.MemberUploads, s.fixed.MemberUploads)
	set(&out.EbookFolder, v.EbookFolder, s.fixed.EbookDir)
	set(&out.KeepAwake, v.KeepAwake, false)
	set(&out.Finished, v.Finished, false)
	return out
}

func set[T any](to *T, chosen *T, fixed bool) {
	if chosen != nil && !fixed {
		*to = *chosen
	}
}

func requireLocal(ctx context.Context) error {
	if ctx.Err() != nil || caller.From(ctx).Kind != caller.LocalAdmin {
		return errLocalOnly
	}
	return nil
}

func (s *Service) change(ctx context.Context, req apigen.ServerSettingsChange) error {
	if err := requireLocal(ctx); err != nil {
		return err
	}
	if req.AwayFromHome != nil && s.fixed.Remote || req.Relay != nil && s.fixed.Relay ||
		req.MemberUploads != nil && s.fixed.MemberUploads || req.EbookFolder != nil && s.fixed.EbookDir {
		return errFixed
	}
	relay, err := chosenRelay(req.Relay)
	if err != nil {
		return err
	}
	folder := req.EbookFolder
	if folder != nil && *folder != "" {
		resolved, ok := s.library.ReadableFolder(*folder)
		if !ok {
			return errFolder
		}
		folder = &resolved
	}

	s.changing.Lock()
	defer s.changing.Unlock()
	s.mu.Lock()
	next := s.saved
	s.mu.Unlock()
	from := s.merge(next)
	choose(&next.AwayFromHome, req.AwayFromHome)
	choose(&next.Relay, relay)
	choose(&next.MemberUploads, req.MemberUploads)
	choose(&next.EbookFolder, folder)
	choose(&next.KeepAwake, req.KeepAwake)
	choose(&next.Finished, req.Finished)
	if err := s.store.save(ctx, next); err != nil {
		return err
	}
	s.mu.Lock()
	s.saved = next
	s.mu.Unlock()
	// The setting is saved, so it must take effect even if the page is closed.
	return s.apply(context.WithoutCancel(ctx), from, s.merge(next))
}

func choose[T any](to **T, chosen *T) {
	if chosen != nil {
		*to = chosen
	}
}

func chosenRelay(req *apigen.ServerRelay) (*config.Relay, error) {
	if req == nil {
		return nil, nil
	}
	if req.Host == "" {
		return &config.Relay{}, nil
	}
	port := func(p *int) int {
		if p == nil {
			return 0
		}
		return *p
	}
	relay, err := config.NewRelay(req.Host, port(req.DerpPort), port(req.StunPort))
	if err != nil {
		return nil, errRelay
	}
	return &relay, nil
}

func (s *Service) backUp(ctx context.Context, now time.Time) (apigen.ServerBackup, error) {
	if err := requireLocal(ctx); err != nil {
		return apigen.ServerBackup{}, err
	}
	if !s.backup.TryLock() {
		return apigen.ServerBackup{}, errBackingUp
	}
	defer s.backup.Unlock()
	dest, err := db.BackupFile(s.dataDir, now)
	if err != nil {
		return apigen.ServerBackup{}, err
	}
	if err := db.Backup(ctx, filepath.Join(s.dataDir, "enzign-audio.db"), dest); err != nil {
		return apigen.ServerBackup{}, err
	}
	return apigen.ServerBackup{Path: dest, CreatedAt: now.UTC().Truncate(time.Second)}, nil
}
