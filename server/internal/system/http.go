package system

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

// Handlers implements the system operations of apigen.StrictServerInterface.
type Handlers struct {
	svc *Service
}

// NewHandlers returns HTTP handlers backed by svc.
func NewHandlers(svc *Service) *Handlers { return &Handlers{svc: svc} }

// GetHealth reports that the server is running.
func (h *Handlers) GetHealth(context.Context, apigen.GetHealthRequestObject) (apigen.GetHealthResponseObject, error) {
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
