package remote

import (
	"context"
	"errors"
	"net/http"
	"time"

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
		items[i] = apigen.Device{Id: d.ID, Name: d.Name, ProfileId: d.ProfileID, PairedAt: d.PairedAt,
			Status: status(d), Fingerprint: fingerprint(d)}
	}
	return apigen.ListDevices200JSONResponse{Items: items}, nil
}

func status(d Device) *apigen.DeviceStatus {
	s := apigen.Pending
	if d.Approved {
		s = apigen.Approved
	}
	return &s
}

func fingerprint(d Device) *string {
	if f := d.Fingerprint(); f != "" {
		return &f
	}
	return nil
}

// ApproveDevice lets a pending device use the server.
func (h *DeviceHandlers) ApproveDevice(ctx context.Context, req apigen.ApproveDeviceRequestObject) (apigen.ApproveDeviceResponseObject, error) {
	err := h.svc.Approve(ctx, req.DeviceId)
	p, ok := problemFor(err)
	switch {
	case !ok && err != nil:
		return nil, err
	case !ok:
		return apigen.ApproveDevice204Response{}, nil
	case p.Status == http.StatusForbidden:
		return apigen.ApproveDevice403ApplicationProblemPlusJSONResponse{DeviceProblemApplicationProblemPlusJSONResponse: apigen.DeviceProblemApplicationProblemPlusJSONResponse(p)}, nil
	default:
		return apigen.ApproveDevice404ApplicationProblemPlusJSONResponse(p), nil
	}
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
	var validFor time.Duration
	if req.Body.ValidMinutes != nil {
		validFor = time.Duration(*req.Body.ValidMinutes) * time.Minute
	}
	homeOnly := req.Body.HomeOnly != nil && *req.Body.HomeOnly
	var pairing Pairing
	var err error
	if req.Body.ProfileId != nil {
		pairing, err = h.svc.CreatePairingFor(ctx, *req.Body.ProfileId, homeOnly, validFor)
	} else {
		pairing, err = h.svc.CreatePairing(ctx, req.Body.ProfileName, homeOnly, validFor)
	}
	p, ok := problemFor(err)
	if !ok {
		if err != nil {
			return nil, err
		}
		response := apigen.CreatePairing201JSONResponse{
			Body:    apigen.Pairing{Link: pairing.Link, Address: pairing.Address, Code: pairing.Code, ExpiresAt: pairing.ExpiresAt},
			Headers: apigen.CreatePairing201ResponseHeaders{CacheControl: "private, no-store"},
		}
		if pairing.HomeOnly {
			response.Body.HomeOnly = &pairing.HomeOnly
		}
		return response, nil
	}
	switch p.Status {
	case http.StatusBadRequest:
		return apigen.CreatePairing400ApplicationProblemPlusJSONResponse{DeviceProblemApplicationProblemPlusJSONResponse: apigen.DeviceProblemApplicationProblemPlusJSONResponse(p)}, nil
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
	var id string
	if req.Body.PairingId != nil {
		id = *req.Body.PairingId
	}
	paired, err := h.svc.Redeem(ctx, req.Body.Code, req.Body.DeviceName, id)
	p, ok := problemFor(err)
	if !ok {
		if err != nil {
			return nil, err
		}
		return apigen.RedeemPairing200JSONResponse{
			DeviceId: paired.ID, ProfileId: paired.ProfileID, ServerAddress: paired.ServerAddress, Lan: paired.LAN,
			Status: status(paired.Device), Fingerprint: fingerprint(paired.Device),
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
	ErrLANUnavailable:    {http.StatusConflict, "home-network-unavailable"},
	ErrProfileNotFound:   {http.StatusNotFound, "profile-not-found"},
	ErrTooManyPairings:   {http.StatusTooManyRequests, "too-many-pairings"},
	ErrUnavailable:       {http.StatusServiceUnavailable, "remote-access-unavailable"},
	ErrDeviceNotFound:    {http.StatusNotFound, "device-not-found"},
	ErrInvalidDeviceName: {http.StatusBadRequest, "invalid-device-name"},
	ErrInvalidCode:       {http.StatusForbidden, "invalid-pairing-code"},
	ErrNotPairingAddress: {http.StatusForbidden, "not-a-pairing-address"},
	ErrAlreadyPaired:     {http.StatusConflict, "device-already-paired"},
	ErrInvalidLifetime:   {http.StatusBadRequest, "invalid-pairing-lifetime"},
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
