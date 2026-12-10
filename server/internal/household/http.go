package household

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// AdminHandlers implements the household operations of the generated API.
type AdminHandlers struct {
	svc *Service
}

// NewHandlers builds the household handlers.
func NewHandlers(svc *Service) *AdminHandlers { return &AdminHandlers{svc} }

// ListProfiles returns the household profiles in display-name order.
func (h *AdminHandlers) ListProfiles(ctx context.Context, _ apigen.ListProfilesRequestObject) (apigen.ListProfilesResponseObject, error) {
	items, err := readAsAdmin(ctx, h.svc.store, listProfiles)
	return apigen.ListProfiles200JSONResponse{Items: items}, err
}

// CreateProfile adds a profile with the requested role.
func (h *AdminHandlers) CreateProfile(ctx context.Context, req apigen.CreateProfileRequestObject) (apigen.CreateProfileResponseObject, error) {
	p, err := h.svc.createProfile(ctx, *req.Body)
	if invalid, ok := errors.AsType[invalidInput](err); ok {
		return apigen.CreateProfile400ApplicationProblemPlusJSONResponse{
			BadProfileInputApplicationProblemPlusJSONResponse: badInputProblem(invalid),
		}, nil
	}
	return apigen.CreateProfile201JSONResponse(p), err
}

// UpdateProfile changes a profile's display name, role or both.
func (h *AdminHandlers) UpdateProfile(ctx context.Context, req apigen.UpdateProfileRequestObject) (apigen.UpdateProfileResponseObject, error) {
	p, err := h.svc.updateProfile(ctx, req.ProfileId, *req.Body)
	if invalid, ok := errors.AsType[invalidInput](err); ok {
		return apigen.UpdateProfile400ApplicationProblemPlusJSONResponse{
			BadProfileInputApplicationProblemPlusJSONResponse: badInputProblem(invalid),
		}, nil
	}
	if missing, ok := errors.AsType[notFound](err); ok {
		return apigen.UpdateProfile404ApplicationProblemPlusJSONResponse{
			HouseholdNotFoundApplicationProblemPlusJSONResponse: notFoundProblem(missing),
		}, nil
	}
	if conflict, ok := errors.AsType[lastAdmin](err); ok {
		return apigen.UpdateProfile409ApplicationProblemPlusJSONResponse{
			LastAdminApplicationProblemPlusJSONResponse: lastAdminProblem(conflict),
		}, nil
	}
	return apigen.UpdateProfile200JSONResponse(p), err
}

// DeleteProfile deletes a profile and its device credentials.
func (h *AdminHandlers) DeleteProfile(ctx context.Context, req apigen.DeleteProfileRequestObject) (apigen.DeleteProfileResponseObject, error) {
	err := h.svc.deleteProfile(ctx, req.ProfileId)
	if missing, ok := errors.AsType[notFound](err); ok {
		return apigen.DeleteProfile404ApplicationProblemPlusJSONResponse{
			HouseholdNotFoundApplicationProblemPlusJSONResponse: notFoundProblem(missing),
		}, nil
	}
	if conflict, ok := errors.AsType[lastAdmin](err); ok {
		return apigen.DeleteProfile409ApplicationProblemPlusJSONResponse{
			LastAdminApplicationProblemPlusJSONResponse: lastAdminProblem(conflict),
		}, nil
	}
	return apigen.DeleteProfile204Response{}, err
}

// ListDevices returns household devices, including revoked devices.
func (h *AdminHandlers) ListDevices(ctx context.Context, _ apigen.ListDevicesRequestObject) (apigen.ListDevicesResponseObject, error) {
	items, err := readAsAdmin(ctx, h.svc.store, listDevices)
	return apigen.ListDevices200JSONResponse{Items: items}, err
}

// RevokeDevice prevents further authentication with an issued credential.
func (h *AdminHandlers) RevokeDevice(ctx context.Context, req apigen.RevokeDeviceRequestObject) (apigen.RevokeDeviceResponseObject, error) {
	err := h.svc.revokeDevice(ctx, req.DeviceId)
	if missing, ok := errors.AsType[notFound](err); ok {
		return apigen.RevokeDevice404ApplicationProblemPlusJSONResponse{
			HouseholdNotFoundApplicationProblemPlusJSONResponse: notFoundProblem(missing),
		}, nil
	}
	if conflict, ok := errors.AsType[lastAdmin](err); ok {
		return apigen.RevokeDevice409ApplicationProblemPlusJSONResponse{
			LastAdminApplicationProblemPlusJSONResponse: lastAdminProblem(conflict),
		}, nil
	}
	return apigen.RevokeDevice204Response{}, err
}

func badInputProblem(err invalidInput) apigen.BadProfileInputApplicationProblemPlusJSONResponse {
	p := httpx.NewProblem(http.StatusBadRequest, "", "")
	detail := err.Error()
	p.Detail = &detail
	return apigen.BadProfileInputApplicationProblemPlusJSONResponse(p)
}

func notFoundProblem(err notFound) apigen.HouseholdNotFoundApplicationProblemPlusJSONResponse {
	p := httpx.NewProblem(http.StatusNotFound, "", "")
	detail := err.Error()
	p.Detail = &detail
	return apigen.HouseholdNotFoundApplicationProblemPlusJSONResponse(p)
}

func lastAdminProblem(err lastAdmin) apigen.LastAdminApplicationProblemPlusJSONResponse {
	p := httpx.NewProblem(http.StatusConflict, "", "")
	detail := err.Error()
	p.Detail = &detail
	return apigen.LastAdminApplicationProblemPlusJSONResponse(p)
}
