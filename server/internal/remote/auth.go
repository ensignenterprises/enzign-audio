package remote

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

const (
	deviceNotPairedType       = "https://github.com/ensignenterprises/enzign-audio/problems/device-not-paired"
	devicePendingApprovalType = "https://github.com/ensignenterprises/enzign-audio/problems/device-pending-approval"
)

// authenticate checks every request against the device table, so a device
// removed while connected loses access on its next request.
func (s *Service) authenticate(api http.Handler, lookup func(*http.Request) (Device, error), challenge string) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ctx := r.Context()
		dev, err := lookup(r)
		admin := false
		if err == nil {
			admin, err = s.profiles.IsAdmin(ctx, dev.ProfileID)
		}
		if errors.Is(err, ErrDeviceNotFound) || errors.Is(err, ErrProfileNotFound) {
			deviceUnauthorized(w, challenge)
			return
		}
		if err != nil {
			httpx.InternalError(w, r, err)
			return
		}
		if !dev.Approved {
			w.Header().Set("Cache-Control", "no-store")
			httpx.WriteProblem(w, httpx.NewProblem(http.StatusForbidden, devicePendingApprovalType, "Device waiting for approval"))
			return
		}
		// Revoking the device cancels this request, even mid-way. The request
		// context derives from the pairing's, so revoking cancels it before
		// Revoke returns; the connection's end cancels it asynchronously.
		pairing, release := s.grants.acquire(dev.ID)
		defer release()
		reqCtx, cancel := context.WithCancel(pairing)
		defer cancel()
		defer context.AfterFunc(ctx, cancel)()
		ctx = valuesFrom{Context: reqCtx, values: ctx}
		if r.Context().Err() != nil || ctx.Err() != nil {
			deviceUnauthorized(w, challenge)
			return
		}
		ctx = caller.With(ctx, caller.Caller{Kind: caller.Device, DeviceID: dev.ID, ProfileID: dev.ProfileID, Admin: admin})
		api.ServeHTTP(w, r.WithContext(ctx))
	})
}

// valuesFrom is a context whose cancellation comes from Context and whose
// values come from values.
type valuesFrom struct {
	context.Context
	values context.Context
}

func (c valuesFrom) Value(key any) any { return c.values.Value(key) }

func deviceUnauthorized(w http.ResponseWriter, challenge string) {
	w.Header().Set("Connection", "close")
	if challenge != "" {
		w.Header().Set("WWW-Authenticate", challenge)
	}
	httpx.WriteProblem(w, httpx.NewProblem(http.StatusUnauthorized, deviceNotPairedType, "Device not paired"))
}
