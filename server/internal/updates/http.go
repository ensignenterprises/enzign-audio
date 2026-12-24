package updates

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

// UpdateHandlers implements the server update operations of the generated interface.
type UpdateHandlers struct{ svc *Service }

// NewHandlers returns the update handlers.
func NewHandlers(svc *Service) *UpdateHandlers { return &UpdateHandlers{svc: svc} }

func problem(status int, slug, detail string) apigen.Problem {
	p := httpx.NewProblem(status, "https://github.com/ensignenterprises/enzign-audio/problems/"+slug, "")
	p.Detail = &detail
	return p
}

func forbidden() apigen.Problem {
	return problem(http.StatusForbidden, "update-forbidden", "Only admins can update the server.")
}

// present turns the updater's answer into the contract's. No updater is an
// answer too.
func (h *UpdateHandlers) present(s updateipc.Status, err error) (apigen.ServerUpdate, error) {
	out := apigen.ServerUpdate{State: apigen.ServerUpdateState(s.State), CurrentVersion: h.svc.version}
	if errors.Is(err, errOff) {
		out.State = apigen.ServerUpdateStateOff
		return out, nil
	}
	if err != nil {
		return out, err
	}
	optional := func(value string) *string {
		if value == "" {
			return nil
		}
		return &value
	}
	out.Channel, out.Version = optional(s.Channel), optional(s.Version)
	out.Step, out.Problem = optional(string(s.Step)), optional(string(s.Problem))
	if !s.CheckedAt.IsZero() {
		out.CheckedAt = &s.CheckedAt
	}
	if s.Last != nil {
		out.Last = &apigen.ServerUpdateResult{
			Version: s.Last.Version, Outcome: string(s.Last.Outcome), FinishedAt: s.Last.FinishedAt,
		}
	}
	return out, nil
}

// GetServerUpdate says what the updater knows.
func (h *UpdateHandlers) GetServerUpdate(ctx context.Context, _ apigen.GetServerUpdateRequestObject) (apigen.GetServerUpdateResponseObject, error) {
	out, err := h.present(h.svc.Status(ctx))
	if errors.Is(err, errForbidden) {
		return apigen.GetServerUpdate403ApplicationProblemPlusJSONResponse{UpdateProblemApplicationProblemPlusJSONResponse: apigen.UpdateProblemApplicationProblemPlusJSONResponse(forbidden())}, nil
	}
	return apigen.GetServerUpdate200JSONResponse(out), err
}

// CheckServerUpdate looks for a new version.
func (h *UpdateHandlers) CheckServerUpdate(ctx context.Context, _ apigen.CheckServerUpdateRequestObject) (apigen.CheckServerUpdateResponseObject, error) {
	out, err := h.present(h.svc.Check(ctx))
	if errors.Is(err, errForbidden) {
		return apigen.CheckServerUpdate403ApplicationProblemPlusJSONResponse{UpdateProblemApplicationProblemPlusJSONResponse: apigen.UpdateProblemApplicationProblemPlusJSONResponse(forbidden())}, nil
	}
	return apigen.CheckServerUpdate202JSONResponse(out), err
}

// InstallServerUpdate starts an update.
func (h *UpdateHandlers) InstallServerUpdate(ctx context.Context, req apigen.InstallServerUpdateRequestObject) (apigen.InstallServerUpdateResponseObject, error) {
	status, err := h.svc.Install(ctx, req.Body.Version)
	switch {
	case errors.Is(err, errForbidden):
		return apigen.InstallServerUpdate403ApplicationProblemPlusJSONResponse(forbidden()), nil
	case errors.Is(err, errRefused), errors.Is(err, errOff):
		return apigen.InstallServerUpdate409ApplicationProblemPlusJSONResponse(
			problem(http.StatusConflict, "update-not-on-offer", "That version can't be installed now. Check for updates again.")), nil
	}
	out, err := h.present(status, err)
	return apigen.InstallServerUpdate202JSONResponse(out), err
}
