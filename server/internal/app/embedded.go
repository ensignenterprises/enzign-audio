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
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
	"github.com/ensignenterprises/enzign-audio/server/internal/profiles"
)

// Embedded owns one loopback server and its app-private SQLite database.
type Embedded struct {
	Connection apigen.LANConnection
	server     *http.Server
	app        *App
	database   *db.DB
	cancel     context.CancelFunc
	closeOnce  sync.Once
	closeErr   error
}

// StartEmbedded opens the generated API on an ephemeral IPv4 loopback port.
// The caller provides app-private storage and a user-selected local folder.
func StartEmbedded(dataDir, folderRoot string) (_ *Embedded, retErr error) {
	if !filepath.IsAbs(dataDir) || !filepath.IsAbs(folderRoot) {
		return nil, errors.New("embedded engine requires absolute local folders")
	}
	root, err := filepath.EvalSymlinks(folderRoot)
	if err != nil {
		return nil, errors.New("embedded library folder is inaccessible")
	}
	if info, err := os.Stat(root); err != nil || !info.IsDir() {
		return nil, errors.New("embedded library folder is inaccessible")
	}

	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	defer func() {
		if retErr != nil {
			_ = listener.Close()
		}
	}()
	database, err := db.Open(filepath.Join(dataDir, "enzign-embedded.db"))
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithCancel(context.Background())
	engine := &Embedded{database: database, cancel: cancel}
	defer func() {
		if retErr != nil {
			retErr = errors.Join(retErr, engine.Close())
		}
	}()
	cfg := config.Config{
		DataDir: dataDir, EbookDir: root, OwnerName: config.Defaults().OwnerName,
		LibraryRoots: []config.LibraryRoot{{Path: root, Kind: config.Spoken}},
	}
	engine.app, err = newApp(ctx, cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{}, probe.MP4{}, root)
	if err != nil {
		return nil, err
	}
	profileID, err := embeddedProfile(ctx, database)
	if err != nil {
		return nil, err
	}
	addr := listener.Addr().(*net.TCPAddr).AddrPort()
	tls, connection, handler, err := engine.app.remote.EmbeddedListener(ctx, addr, profileID, engine.app.Handler)
	if err != nil {
		return nil, err
	}
	engine.Connection = *connection
	engine.server = &http.Server{
		TLSConfig: tls, Handler: handler, ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout: 30 * time.Second, IdleTimeout: time.Minute,
		BaseContext: func(net.Listener) context.Context { return ctx },
	}
	go func() { _ = engine.server.ServeTLS(listener, "", "") }()
	return engine, nil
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
		return "", errors.New("embedded database has no admin profile")
	}
	return owner.ID, nil
}

// Close cancels scans and requests, then closes SQLite. It is idempotent.
func (e *Embedded) Close() error {
	e.closeOnce.Do(func() {
		e.cancel()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if e.server != nil {
			if err := e.server.Shutdown(ctx); err != nil {
				e.closeErr = errors.Join(err, e.server.Close())
			}
		}
		if e.app != nil {
			e.closeErr = errors.Join(e.closeErr, e.app.Close(ctx))
		}
		e.closeErr = errors.Join(e.closeErr, e.database.Close())
	})
	return e.closeErr
}
