// Command enzign-audio runs the Enzign Archive server. The pair, devices,
// revoke, setup and profile subcommands administer a running server (ADR 0012).
// backup copies the database of a running server and restore puts a copy back.
// import-local-audio moves a Local Audio household over (ADR 0013).
package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/app"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/homeaddr"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/privatedir"
	"github.com/ensignenterprises/enzign-audio/server/internal/setup/page"
)

func main() {
	args := os.Args[1:]
	var err error
	switch {
	case len(args) > 0 && isAdminCommand(args[0]):
		err = runAdmin(args, os.Getenv, os.Stdout)
	case len(args) > 0 && args[0] == "backup":
		err = runBackup(args[1:], os.Getenv, time.Now(), os.Stdout)
	case len(args) > 0 && args[0] == "restore":
		err = runRestore(args[1:], os.Getenv, os.Stdout)
	case len(args) > 0 && args[0] == "import-ebooks":
		err = runImportEbooks(args[1:], os.Getenv, os.Stdout)
	case len(args) > 0 && args[0] == "import-local-audio":
		err = runImportLocalAudio(args[1:], os.Getenv, os.Stdout)
	default:
		err = run(args, os.Getenv, listen)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "enzign-audio:", err)
		os.Exit(1)
	}
}

func run(args []string, getenv func(string) string, listen func(network, address string) (net.Listener, error)) (retErr error) {
	cfg, err := config.Load(args, getenv)
	if err != nil {
		return err
	}
	log := slog.New(slog.NewTextHandler(os.Stderr, &slog.HandlerOptions{Level: cfg.LogLevel}))

	// Bind before opening the database: a server that can't listen must exit
	// without migrating, so the previous version can still start.
	ln, err := listen("tcp", cfg.Listen)
	if err != nil {
		return err
	}
	defer func() { _ = ln.Close() }()
	bound, ok := ln.Addr().(*net.TCPAddr)
	if !ok {
		return errors.New("listen did not return a TCP address")
	}
	if err := privatedir.Make(cfg.DataDir); err != nil {
		return fmt.Errorf("data directory: %w", err)
	}
	adminLn, err := listen("unix", adminSocket(cfg.DataDir))
	if err != nil {
		return fmt.Errorf("admin socket: %w", err)
	}
	defer func() { _ = adminLn.Close() }()

	database, err := db.Open(filepath.Join(cfg.DataDir, "enzign-audio.db"))
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, database.Close()) }()

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if cfg.StopWithStdin {
		go func() {
			_, _ = io.Copy(io.Discard, os.Stdin)
			stop()
		}()
	}
	home := cfg.LANAddress(bound.AddrPort())
	if cfg.LANAuto {
		addr, ok := homeaddr.Find()
		if !ok {
			addr = netip.AddrFrom4([4]byte{127, 0, 0, 1}) // until there is a network
		}
		home = netip.AddrPortFrom(addr, bound.AddrPort().Port())
	}
	application, err := app.New(ctx, cfg, log, database, home)
	if err != nil {
		return err
	}
	application.UseSetupPage(page.New(log))
	if cfg.LANAuto {
		go application.FollowHome(ctx, log, home.Port(), homeaddr.Find)
	}
	lan := newLANServer(ctx, application)
	admin := newServer(ctx, app.LocalAdmin(application))
	servers := []*http.Server{lan, admin}
	log.Info("server started", "version", buildinfo.Version, "listen", ln.Addr().String())

	errc := make(chan error, len(servers))
	go func() { errc <- lan.ServeTLS(ln, "", "") }()
	go func() { errc <- admin.Serve(adminLn) }()
	var serveErr error
	select {
	case serveErr = <-errc:
	case <-ctx.Done():
	}

	shutdownCtx, cancelShutdown := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancelShutdown()
	defer func() { retErr = errors.Join(retErr, application.Close(shutdownCtx)) }()
	for _, srv := range servers {
		retErr = errors.Join(retErr, srv.Shutdown(shutdownCtx))
	}
	if serveErr != nil {
		return errors.Join(serveErr, retErr)
	}
	log.Info("shutting down")
	for range servers {
		if err := <-errc; !errors.Is(err, http.ErrServerClosed) {
			retErr = errors.Join(retErr, err)
		}
	}
	return retErr
}

func newLANServer(ctx context.Context, application *app.App) *http.Server {
	server := newServer(ctx, application.LAN)
	server.TLSConfig = application.TLSConfig
	// Go's HTTP/2 frame tracing can emit credentials and pairing responses.
	server.Protocols = new(http.Protocols)
	server.Protocols.SetHTTP1(true)
	return server
}

func newServer(ctx context.Context, h http.Handler) *http.Server {
	return &http.Server{
		Handler:           h,
		ReadHeaderTimeout: 10 * time.Second,
		// Bounds reading a request body, which handlers decode before they
		// check the caller. Responses, such as streams, are not limited.
		ReadTimeout: 30 * time.Second,
		IdleTimeout: 2 * time.Minute,
		BaseContext: func(net.Listener) context.Context { return ctx },
	}
}
