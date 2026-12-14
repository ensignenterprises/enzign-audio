package profiles

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// ProfileHandlers implements the profile operations of the generated API.
type ProfileHandlers struct {
	svc     *Service
	devices Devices
}

// NewHandlers returns HTTP handlers backed by svc. Deleting a profile
// revokes its devices through devices.
func NewHandlers(svc *Service, devices Devices) *ProfileHandlers {
	return &ProfileHandlers{svc: svc, devices: devices}
}

// GetMe returns the calling device's profile.
func (h *ProfileHandlers) GetMe(ctx context.Context, _ apigen.GetMeRequestObject) (apigen.GetMeResponseObject, error) {
	c := caller.From(ctx)
	if c.Kind != caller.Device {
		return apigen.GetMe404ApplicationProblemPlusJSONResponse{ProfileProblemApplicationProblemPlusJSONResponse: wrap(ErrNoProfile)}, nil
	}
	p, err := h.svc.Get(ctx, c.ProfileID)
	if errors.Is(err, ErrNotFound) {
		return apigen.GetMe404ApplicationProblemPlusJSONResponse{ProfileProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.GetMe200JSONResponse{DeviceId: c.DeviceID, Profile: toAPI(p)}, nil
}

// ListProfiles returns every profile. It requires an admin.
func (h *ProfileHandlers) ListProfiles(ctx context.Context, _ apigen.ListProfilesRequestObject) (apigen.ListProfilesResponseObject, error) {
	if !caller.From(ctx).IsAdmin() {
		return apigen.ListProfiles403ApplicationProblemPlusJSONResponse{ProfileProblemApplicationProblemPlusJSONResponse: wrap(ErrForbidden)}, nil
	}
	list, err := h.svc.List(ctx)
	if err != nil {
		return nil, err
	}
	items := make([]apigen.Profile, len(list))
	for i, p := range list {
		items[i] = toAPI(p)
	}
	return apigen.ListProfiles200JSONResponse{Items: items}, nil
}

// CreateProfile adds a profile, a member unless the request says admin.
func (h *ProfileHandlers) CreateProfile(ctx context.Context, req apigen.CreateProfileRequestObject) (apigen.CreateProfileResponseObject, error) {
	if !caller.From(ctx).IsAdmin() {
		return apigen.CreateProfile403ApplicationProblemPlusJSONResponse(problem(ErrForbidden)), nil
	}
	role := Member
	if req.Body.Role != nil {
		role = Role(*req.Body.Role)
	}
	p, err := h.svc.Create(ctx, req.Body.DisplayName, role)
	if err == nil {
		return apigen.CreateProfile201JSONResponse(toAPI(p)), nil
	}
	switch status(err) {
	case http.StatusBadRequest:
		return apigen.CreateProfile400ApplicationProblemPlusJSONResponse{ProfileProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	case http.StatusConflict:
		return apigen.CreateProfile409ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	return nil, err
}

// RenameProfile changes a profile's display name. It requires an admin.
func (h *ProfileHandlers) RenameProfile(ctx context.Context, req apigen.RenameProfileRequestObject) (apigen.RenameProfileResponseObject, error) {
	if !caller.From(ctx).IsAdmin() {
		return apigen.RenameProfile403ApplicationProblemPlusJSONResponse(problem(ErrForbidden)), nil
	}
	p, err := h.svc.Rename(ctx, req.ProfileId, req.Body.DisplayName)
	if err == nil {
		return apigen.RenameProfile200JSONResponse(toAPI(p)), nil
	}
	switch status(err) {
	case http.StatusBadRequest:
		return apigen.RenameProfile400ApplicationProblemPlusJSONResponse{ProfileProblemApplicationProblemPlusJSONResponse: wrap(err)}, nil
	case http.StatusNotFound:
		return apigen.RenameProfile404ApplicationProblemPlusJSONResponse(problem(err)), nil
	case http.StatusConflict:
		return apigen.RenameProfile409ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	return nil, err
}

// DeleteProfile revokes a profile's devices and deletes it with its data.
func (h *ProfileHandlers) DeleteProfile(ctx context.Context, req apigen.DeleteProfileRequestObject) (apigen.DeleteProfileResponseObject, error) {
	c := caller.From(ctx)
	if !c.IsAdmin() {
		return apigen.DeleteProfile403ApplicationProblemPlusJSONResponse{ProfileProblemApplicationProblemPlusJSONResponse: wrap(ErrForbidden)}, nil
	}
	var err error
	if c.Kind == caller.Device && c.ProfileID == req.ProfileId {
		err = ErrOwnProfile
	} else {
		err = h.svc.DeleteWithDevices(ctx, req.ProfileId, h.devices)
	}
	if err == nil {
		return apigen.DeleteProfile204Response{}, nil
	}
	switch status(err) {
	case http.StatusNotFound:
		return apigen.DeleteProfile404ApplicationProblemPlusJSONResponse(problem(err)), nil
	case http.StatusConflict:
		return apigen.DeleteProfile409ApplicationProblemPlusJSONResponse(problem(err)), nil
	}
	return nil, err
}

func toAPI(p Profile) apigen.Profile {
	return apigen.Profile{Id: p.ID, DisplayName: p.DisplayName, Role: apigen.ProfileRole(p.Role), CreatedAt: p.CreatedAt}
}

// problems maps each service error to its HTTP status and problem type.
var problems = map[Error]struct {
	status int
	slug   string
}{
	ErrInvalidName:   {http.StatusBadRequest, "invalid-profile-name"},
	ErrInvalidRole:   {http.StatusBadRequest, "invalid-profile-role"},
	ErrDuplicateName: {http.StatusConflict, "profile-name-taken"},
	ErrNotFound:      {http.StatusNotFound, "profile-not-found"},
	ErrAdminRequired: {http.StatusConflict, "first-profile-must-be-admin"},
	ErrLastAdmin:     {http.StatusConflict, "last-admin"},
	ErrOwnProfile:    {http.StatusConflict, "own-profile"},
	ErrForbidden:     {http.StatusForbidden, "admin-required"},
	ErrNoProfile:     {http.StatusNotFound, "no-profile"},
}

// status returns the HTTP status for a profile error, or 0 for other errors.
func status(err error) int {
	if e, ok := errors.AsType[Error](err); ok {
		return problems[e].status
	}
	return 0
}

// problem builds the client-safe problem for a profile error.
func problem(err error) apigen.Problem {
	e, _ := errors.AsType[Error](err)
	m := problems[e]
	p := httpx.NewProblem(m.status, "https://github.com/ensignenterprises/enzign-audio/problems/"+m.slug, "")
	detail := string(e)
	p.Detail = &detail
	return p
}

func wrap(err error) apigen.ProfileProblemApplicationProblemPlusJSONResponse {
	return apigen.ProfileProblemApplicationProblemPlusJSONResponse(problem(err))
}
