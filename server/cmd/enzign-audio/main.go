// Command enzign-audio runs the Enzign Audio server.
package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/app"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

const databaseFilename = "enzign-audio.db"

func main() {
	if err := runCommand(os.Args[1:], os.Getenv, net.Listen, os.Stdout); err != nil {
		fmt.Fprintln(os.Stderr, "enzign-audio:", err)
		os.Exit(1)
	}
}

func runCommand(args []string, getenv func(string) string, listen func(string, string) (net.Listener, error), stdout io.Writer) error {
	if len(args) != 0 && (args[0] == "admin" || args[0] == "device" || args[0] == "household") {
		return runLocalHouseholdCommand(context.Background(), args, getenv, stdout)
	}
	return run(args, getenv, listen)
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

	database, err := db.Open(filepath.Join(cfg.DataDir, databaseFilename))
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, database.Close()) }()

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	application, err := app.New(ctx, cfg, log, database)
	if err != nil {
		return err
	}
	srv := newHTTPServer(ctx, application)
	if !cfg.ListenOnLoopback() {
		slog.New(slog.NewTextHandler(os.Stderr, nil)).Warn(
			"insecure LAN HTTP sends device bearer credentials and traffic in plaintext",
			"listen", ln.Addr().String(),
		)
	}
	log.Info("server started", "version", buildinfo.Version, "listen", ln.Addr().String())

	errc := make(chan error, 1)
	go func() { errc <- srv.Serve(ln) }()
	var serveErr error
	select {
	case serveErr = <-errc:
	case <-ctx.Done():
	}

	shutdownCtx, cancelShutdown := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancelShutdown()
	defer func() { retErr = errors.Join(retErr, application.Close(shutdownCtx)) }()
	if serveErr != nil {
		return serveErr
	}
	log.Info("shutting down")
	if err := srv.Shutdown(shutdownCtx); err != nil {
		return err
	}
	if err := <-errc; !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

func newHTTPServer(ctx context.Context, handler http.Handler) *http.Server {
	return &http.Server{
		Handler:           handler,
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       30 * time.Second,
		IdleTimeout:       2 * time.Minute,
		BaseContext:       func(net.Listener) context.Context { return ctx },
	}
}
