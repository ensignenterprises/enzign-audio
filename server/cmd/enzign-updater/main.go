//go:build unix

// Command enzign-updater installs new versions of the server next to it in a
// Docker Compose project, when the server asks over a private Unix socket
// (ADR 0027).
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"syscall"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo"
	"github.com/ensignenterprises/enzign-audio/server/internal/updater"
)

// Paths inside the container, mounted by deploy/compose.yaml.
const (
	projectMount = "/project"
	stateDir     = "/state"
	socketPath   = "/run/enzign-updater/updater.sock"
)

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	var err error
	if args := os.Args[1:]; len(args) == 4 && args[0] == "handoff" {
		err = handoff(ctx, args[1], args[2], args[3])
	} else {
		err = run(ctx)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "enzign-updater:", err)
		os.Exit(1)
	}
}

func handoff(ctx context.Context, project, dir, old string) error {
	compose := updater.Compose{Project: project, Dir: dir, Home: os.TempDir()}
	if err := compose.LinkDir(projectMount); err != nil {
		return err
	}
	return compose.Handoff(ctx, old)
}

func run(ctx context.Context) error {
	log := slog.New(slog.NewTextHandler(os.Stderr, nil))
	home := filepath.Join(stateDir, "home")
	if err := os.MkdirAll(home, 0o700); err != nil {
		return err
	}
	compose, err := updater.FindCompose(ctx, home)
	if err != nil {
		return err
	}
	if err := compose.LinkDir(projectMount); err != nil {
		return err
	}
	source, verifier := releases(home)
	u, err := updater.New(updater.Options{
		Host: compose, Source: source, Verifier: verifier, StateDir: stateDir,
		ReplaceSelf: compose.ReplaceSelf(source, verifier), Log: log,
	})
	if err != nil {
		return err
	}
	ln, err := listen(socketPath, os.Getenv("ENZIGN_UPDATER_CLIENT_UID"))
	if err != nil {
		return err
	}
	u.Recover(ctx)
	defer u.Wait()
	srv := &http.Server{Handler: u.Handler(ctx), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second}
	log.Info("updater started", "version", buildinfo.Version, "project", compose.Project)
	errc := make(chan error, 1)
	go func() { errc <- srv.Serve(ln) }()
	select {
	case err := <-errc:
		return err
	case <-ctx.Done():
	}
	closing, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return srv.Shutdown(closing)
}

// listen binds the socket so that only the server's user, client, can open it.
// The folder belongs to the updater, so the server can't put another in its place.
func listen(path, client string) (net.Listener, error) {
	uid, err := strconv.Atoi(client)
	if err != nil || uid < 0 {
		return nil, errors.New("ENZIGN_UPDATER_CLIENT_UID must be the server's numeric user")
	}
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	old := syscall.Umask(0o177)
	ln, err := net.Listen("unix", path)
	syscall.Umask(old)
	if err != nil {
		return nil, err
	}
	if err := os.Lchown(path, uid, -1); err != nil {
		return nil, errors.Join(err, ln.Close())
	}
	return ln, nil
}
