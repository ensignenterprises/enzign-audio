package remote

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// DeviceHandlers implements the device operations of the generated API.
type DeviceHandlers struct{ svc *Service }

// NewHandlers returns HTTP handlers backed by svc.
func NewHandlers(svc *Service) *DeviceHandlers { return &DeviceHandlers{svc: svc} }

// ListDevices returns all paired devices.
func (h *DeviceHandlers) ListDevices(ctx context.Context, _ apigen.ListDevicesRequestObject) (apigen.ListDevicesResponseObject, error) {
	devices, err := h.svc.List(ctx)
	if p, ok := problemFor(err); ok {
		return apigen.ListDevices403ApplicationProblemPlusJSONResponse{DeviceProblemApplicationProblemPlusJSONResponse: apigen.DeviceProblemApplicationProblemPlusJSONResponse(p)}, nil
	}
	if err != nil {
		return nil, err
	}
	items := make([]apigen.Device, len(devices))
	for i, d := range devices {
		items[i] = apigen.Device{Id: d.ID, Name: d.Name, ProfileId: d.ProfileID, PairedAt: d.PairedAt}
	}
	return apigen.ListDevices200JSONResponse{Items: items}, nil
}

// RevokeDevice removes a device and disconnects it.
func (h *DeviceHandlers) RevokeDevice(ctx context.Context, req apigen.RevokeDeviceRequestObject) (apigen.RevokeDeviceResponseObject, error) {
	err := h.svc.Revoke(ctx, req.DeviceId)
	p, ok := problemFor(err)
	switch {
	case !ok && err != nil:
		return nil, err
	case !ok:
		return apigen.RevokeDevice204Response{}, nil
	case p.Status == http.StatusForbidden:
		return apigen.RevokeDevice403ApplicationProblemPlusJSONResponse{DeviceProblemApplicationProblemPlusJSONResponse: apigen.DeviceProblemApplicationProblemPlusJSONResponse(p)}, nil
	default:
		return apigen.RevokeDevice404ApplicationProblemPlusJSONResponse(p), nil
	}
}

// CreatePairing opens a pairing address for a profile.
func (h *DeviceHandlers) CreatePairing(ctx context.Context, req apigen.CreatePairingRequestObject) (apigen.CreatePairingResponseObject, error) {
	pairing, err := h.svc.CreatePairing(ctx, req.Body.ProfileName)
	p, ok := problemFor(err)
	if !ok {
		if err != nil {
			return nil, err
		}
		return apigen.CreatePairing201JSONResponse{
			Link: pairing.Link, Address: pairing.Address, Code: pairing.Code, ExpiresAt: pairing.ExpiresAt,
		}, nil
	}
	switch p.Status {
	case http.StatusForbidden:
		return apigen.CreatePairing403ApplicationProblemPlusJSONResponse(p), nil
	case http.StatusNotFound:
		return apigen.CreatePairing404ApplicationProblemPlusJSONResponse(p), nil
	case http.StatusConflict:
		return apigen.CreatePairing409ApplicationProblemPlusJSONResponse(p), nil
	case http.StatusTooManyRequests:
		return apigen.CreatePairing429ApplicationProblemPlusJSONResponse(p), nil
	default:
		return apigen.CreatePairing503ApplicationProblemPlusJSONResponse(p), nil
	}
}

// RedeemPairing binds the calling app to the pairing's profile.
func (h *DeviceHandlers) RedeemPairing(ctx context.Context, req apigen.RedeemPairingRequestObject) (apigen.RedeemPairingResponseObject, error) {
	paired, err := h.svc.Redeem(ctx, req.Body.Code, req.Body.DeviceName)
	p, ok := problemFor(err)
	if !ok {
		if err != nil {
			return nil, err
		}
		return apigen.RedeemPairing200JSONResponse{
			DeviceId: paired.ID, ProfileId: paired.ProfileID, ServerAddress: paired.ServerAddress,
		}, nil
	}
	switch p.Status {
	case http.StatusBadRequest:
		return apigen.RedeemPairing400ApplicationProblemPlusJSONResponse{DeviceProblemApplicationProblemPlusJSONResponse: apigen.DeviceProblemApplicationProblemPlusJSONResponse(p)}, nil
	case http.StatusConflict:
		return apigen.RedeemPairing409ApplicationProblemPlusJSONResponse(p), nil
	default:
		return apigen.RedeemPairing403ApplicationProblemPlusJSONResponse(p), nil
	}
}

// problems maps each service error to its HTTP status and problem type.
var problems = map[Error]struct {
	status int
	slug   string
}{
	ErrAdminRequired:     {http.StatusForbidden, "admin-required"},
	ErrRemoteDisabled:    {http.StatusConflict, "remote-access-off"},
	ErrProfileNotFound:   {http.StatusNotFound, "profile-not-found"},
	ErrTooManyPairings:   {http.StatusTooManyRequests, "too-many-pairings"},
	ErrUnavailable:       {http.StatusServiceUnavailable, "remote-access-unavailable"},
	ErrDeviceNotFound:    {http.StatusNotFound, "device-not-found"},
	ErrInvalidDeviceName: {http.StatusBadRequest, "invalid-device-name"},
	ErrInvalidCode:       {http.StatusForbidden, "invalid-pairing-code"},
	ErrNotPairingAddress: {http.StatusForbidden, "not-a-pairing-address"},
	ErrAlreadyPaired:     {http.StatusConflict, "device-already-paired"},
}

// problemFor maps a service error to a client-safe problem. Wrapped causes,
// such as relay errors, are not exposed.
func problemFor(err error) (apigen.Problem, bool) {
	e, ok := errors.AsType[Error](err)
	if !ok {
		return apigen.Problem{}, false
	}
	m, ok := problems[e]
	if !ok {
		return apigen.Problem{}, false
	}
	p := httpx.NewProblem(m.status, "https://github.com/ensignenterprises/enzign-audio/problems/"+m.slug, "")
	detail := string(e)
	p.Detail = &detail
	return p, true
}
