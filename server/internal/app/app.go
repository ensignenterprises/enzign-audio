// Package app wires feature packages into one HTTP handler.
// It is the only package allowed to depend on every feature (ADR 0003).
package app

import (
	"log/slog"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
	"github.com/ensignenterprises/enzign-audio/server/internal/system"
)

// APIBase is where the v1 contract is mounted.
const APIBase = "/api/v1"

// api combines each feature's handlers into the generated interface.
// Add one embedded field per feature.
type api struct {
	*system.Handlers
}

var _ apigen.StrictServerInterface = api{}

// New builds the server's HTTP handler.
func New(_ config.Config, log *slog.Logger, database *db.DB) http.Handler {
	sys := system.New(buildinfo.Name, buildinfo.Version, nil, database)

	strict := apigen.NewStrictHandlerWithOptions(api{
		Handlers: system.NewHandlers(sys),
	}, nil, apigen.StrictHTTPServerOptions{
		RequestErrorHandlerFunc:  httpx.BadRequest,
		ResponseErrorHandlerFunc: httpx.InternalError,
	})

	mux := http.NewServeMux()
	apigen.HandlerWithOptions(strict, apigen.StdHTTPServerOptions{
		BaseURL:          APIBase,
		BaseRouter:       mux,
		ErrorHandlerFunc: httpx.BadRequest,
	})
	return httpx.LogRequests(log, httpx.ProblemOnUnmatched(mux))
}
