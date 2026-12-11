// Package app wires feature packages into one HTTP handler.
// It is the only package allowed to depend on every feature (ADR 0003).
package app

import (
	"context"
	"fmt"
	"log/slog"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/media"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
	"github.com/ensignenterprises/enzign-audio/server/internal/profiles"
	"github.com/ensignenterprises/enzign-audio/server/internal/system"
)

// APIBase is where the v1 contract is mounted.
const APIBase = "/api/v1"

// api combines each feature's handlers into the generated interface.
// Add one embedded field per feature.
type api struct {
	*system.Handlers
	*library.HTTPHandlers
	*media.StreamingHandlers
}

var _ apigen.StrictServerInterface = api{}

// App serves HTTP and owns the lifetime of background feature jobs.
type App struct {
	http.Handler
	library *library.Service
}

// Close cancels background work and waits up to the caller's deadline.
func (a *App) Close(ctx context.Context) error { return a.library.Close(ctx) }

// New builds the server's HTTP handler and starts background feature jobs.
func New(ctx context.Context, cfg config.Config, log *slog.Logger, database *db.DB) (*App, error) {
	if err := profiles.New(database).EnsureOwner(ctx, cfg.OwnerName); err != nil {
		return nil, fmt.Errorf("initialize local admin profile: %w", err)
	}
	sys := system.New(buildinfo.Name, buildinfo.Version, nil, database)
	catalog, err := library.New(ctx, database, cfg.LibraryRoots, probe.Prober{Path: cfg.FFprobe}, cfg.LibraryWorkers, log)
	if err != nil {
		return nil, err
	}

	strict := apigen.NewStrictHandlerWithOptions(api{
		Handlers:          system.NewHandlers(sys),
		StreamingHandlers: media.NewHandlers(media.New(libraryTracks{catalog}, cfg.FFmpeg)),
		HTTPHandlers:      library.NewHandlers(catalog, APIBase, func(id string) string { return media.TrackURL(APIBase, id) }),
	}, []apigen.StrictMiddlewareFunc{media.PlaybackRequest}, apigen.StrictHTTPServerOptions{
		RequestErrorHandlerFunc:  httpx.BadRequest,
		ResponseErrorHandlerFunc: httpx.InternalError,
	})

	mux := http.NewServeMux()
	apigen.HandlerWithOptions(strict, apigen.StdHTTPServerOptions{
		BaseURL:          APIBase,
		BaseRouter:       mux,
		ErrorHandlerFunc: httpx.BadRequest,
	})
	return &App{Handler: httpx.LogRequests(log, httpx.ProblemOnUnmatched(mux)), library: catalog}, nil
}
