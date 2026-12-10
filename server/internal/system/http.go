package system

import (
	"context"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

// Handlers implements the system operations of apigen.StrictServerInterface.
type Handlers struct {
	svc *Service
}

// NewHandlers returns HTTP handlers backed by svc.
func NewHandlers(svc *Service) *Handlers { return &Handlers{svc: svc} }

// GetHealth reports whether the server can read its database.
func (h *Handlers) GetHealth(ctx context.Context, _ apigen.GetHealthRequestObject) (apigen.GetHealthResponseObject, error) {
	if !h.svc.Healthy(ctx) {
		return apigen.GetHealth503ApplicationProblemPlusJSONResponse{
			Title:  "Database unavailable",
			Status: http.StatusServiceUnavailable,
		}, nil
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
		Capabilities: i.Capabilities,
	}, nil
}
