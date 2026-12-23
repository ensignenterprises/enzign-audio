package app

import (
	"context"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/media"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
	"github.com/ensignenterprises/enzign-audio/server/internal/profiles"
)

// Embedded is the library engine inside an app (ADR 0020): one loopback
// listener, its app-private database and the audio the app imported.
type Embedded struct {
	Connection apigen.LANConnection
	addr       string
	server     *http.Server
	app        *App
	database   *db.DB
	cancel     context.CancelFunc

	mu       sync.Mutex
	listener net.Listener
	closed   bool
}

// StartEmbedded opens the generated API on an ephemeral IPv4 loopback port.
// dataDir is app-private storage excluded from backups. formats lists the
// container:codec pairs the device plays; imports of others are refused.
func StartEmbedded(dataDir, formats string) (_ *Embedded, retErr error) {
	if !filepath.IsAbs(dataDir) {
		return nil, errors.New("the on-device library needs an absolute folder")
	}
	// Everything inside, including SQLite's own files, is for this user only.
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return nil, errors.New("create the on-device library folder")
	}
	if err := os.Chmod(dataDir, 0o700); err != nil { // #nosec G302 -- a folder needs the execute bit.
		return nil, errors.New("protect the on-device library folder")
	}
	libraryDir := filepath.Join(dataDir, "library")
	roots := []config.LibraryRoot{
		{Path: filepath.Join(libraryDir, "Music"), Kind: config.Music},
		{Path: filepath.Join(libraryDir, "Audiobooks"), Kind: config.Spoken},
	}
	for i := range roots {
		if err := os.MkdirAll(roots[i].Path, 0o700); err != nil {
			return nil, errors.New("create the on-device library folder")
		}
		// The scanner refuses a root reached through a link, as iOS's /var is.
		resolved, err := filepath.EvalSymlinks(roots[i].Path)
		if err != nil {
			return nil, errors.New("open the on-device library folder")
		}
		roots[i].Path = resolved
	}

	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	database, err := db.Open(filepath.Join(dataDir, "library.db"))
	if err != nil {
		return nil, errors.Join(err, listener.Close())
	}
	ctx, cancel := context.WithCancel(context.Background())
	engine := &Embedded{database: database, cancel: cancel, listener: listener, addr: listener.Addr().String()}
	defer func() {
		if retErr != nil {
			retErr = errors.Join(retErr, engine.Close())
		}
	}()
	if err := library.Relocate(ctx, database, roots); err != nil {
		return nil, err
	}
	prober := probe.Native{Plays: func(r probe.Result) bool {
		brand := ""
		if brands := r.RawTags["major_brand"]; len(brands) > 0 {
			brand = brands[0]
		}
		return formats == "" || media.Plays(r.Container, brand, r.Codec, formats)
	}}
	cfg := config.Config{DataDir: dataDir, OwnerName: config.Defaults().OwnerName, LibraryRoots: roots}
	engine.app, err = newApp(ctx, cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{}, prober, filepath.Dir(roots[0].Path))
	if err != nil {
		return nil, err
	}
	profileID, err := embeddedProfile(ctx, database)
	if err != nil {
		return nil, err
	}
	tls, connection, handler, err := engine.app.remote.EmbeddedListener(ctx, listener.Addr().(*net.TCPAddr).AddrPort(), profileID, engine.app.Handler)
	if err != nil {
		return nil, err
	}
	engine.Connection = *connection
	engine.server = &http.Server{
		TLSConfig: tls, Handler: handler, ReadHeaderTimeout: 5 * time.Second, IdleTimeout: time.Minute,
		ErrorLog:    slog.NewLogLogger(slog.DiscardHandler, slog.LevelError),
		BaseContext: func(net.Listener) context.Context { return ctx },
	}
	engine.serve(listener)
	return engine, nil
}

func (e *Embedded) serve(listener net.Listener) {
	go func() { _ = e.server.ServeTLS(listener, "", "") }()
}

// Relisten opens the same port again. iOS can silently close a suspended
// app's listening socket, so the app calls this when it returns to the
// foreground. Open connections continue.
func (e *Embedded) Relisten() error {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.closed {
		return errors.New("the on-device library is closed")
	}
	_ = e.listener.Close()
	listener, err := net.Listen("tcp4", e.addr)
	if err != nil {
		return err
	}
	e.listener = listener
	e.serve(listener)
	return nil
}

func embeddedProfile(ctx context.Context, database *db.DB) (string, error) {
	household, err := profiles.New(database).List(ctx)
	if err != nil {
		return "", err
	}
	var owner profiles.Profile
	for _, profile := range household {
		if profile.Role == profiles.Admin && (owner.ID == "" || profile.CreatedAt.Before(owner.CreatedAt)) {
			owner = profile
		}
	}
	if owner.ID == "" {
		return "", errors.New("the on-device library has no owner profile")
	}
	return owner.ID, nil
}

// Close cancels scans and requests, then closes SQLite. It is idempotent.
func (e *Embedded) Close() error {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.closed {
		return nil
	}
	e.closed = true
	e.cancel()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	var err error
	if e.server != nil {
		// A player may hold a stream open, so don't wait for requests to finish.
		err = e.server.Close()
	}
	_ = e.listener.Close()
	if e.app != nil {
		err = errors.Join(err, e.app.Close(ctx))
	}
	return errors.Join(err, e.database.Close())
}
