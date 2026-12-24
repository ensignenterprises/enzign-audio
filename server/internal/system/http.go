package system

import (
	"context"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// Handlers implements the system operations of apigen.StrictServerInterface.
type Handlers struct {
	svc *Service
}

// NewHandlers returns HTTP handlers backed by svc.
func NewHandlers(svc *Service) *Handlers { return &Handlers{svc: svc} }

// GetHealth reports whether the server can read its database.
func (h *Handlers) GetHealth(ctx context.Context, _ apigen.GetHealthRequestObject) (apigen.GetHealthResponseObject, error) {
	if err := h.svc.CheckHealth(ctx); err != nil {
		const typeURI = "https://github.com/ensignenterprises/enzign-audio/problems/database-unavailable"
		problem := httpx.NewProblem(http.StatusServiceUnavailable, typeURI, "Database unavailable")
		if problem, ok := httpx.MatchProblem[databaseUnavailable](err, problem); ok {
			return apigen.GetHealth503ApplicationProblemPlusJSONResponse(problem), nil
		}
		return nil, err
	}
	return apigen.GetHealth200JSONResponse{Status: "ok"}, nil
}

// GetSystemInfo reports build, API versions and capabilities.
func (h *Handlers) GetSystemInfo(context.Context, apigen.GetSystemInfoRequestObject) (apigen.GetSystemInfoResponseObject, error) {
	i := h.svc.Info()
	return apigen.GetSystemInfo200JSONResponse{
		Name:         i.Name,
		Version:      i.Version,
		ApiVersions:  i.APIVersions,
		ApiRevision:  &i.APIRevision,
		Capabilities: i.Capabilities,
	}, nil
}
