package remote

import (
	"context"
	"crypto/tls"
	"errors"
	"net/http"
	"net/netip"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const embeddedDeviceID = "embedded-local-device"

// EmbeddedListener provisions an approved same-device pairing through the
// native call that starts the engine. The HTTP listener cannot create pairings.
func (s *Service) EmbeddedListener(ctx context.Context, addr netip.AddrPort, profileID string, api http.Handler) (*tls.Config, *apigen.LANConnection, http.Handler, error) {
	if !addr.Addr().IsLoopback() || s.opts.Enabled || s.home().address != "" {
		return nil, nil, nil, errors.New("embedded authentication requires a dedicated loopback listener")
	}
	config, endpoint, err := s.lanIdentity(ctx, addr)
	if err != nil {
		return nil, nil, nil, err
	}
	connection, digest := endpoint.newCredential()
	if err := s.store.replaceEmbeddedCredential(ctx, profileID, digest); err != nil {
		return nil, nil, nil, err
	}
	ordinary := s.authenticate(api, func(r *http.Request) (Device, error) {
		device, err := s.lanDevice(r)
		if err == nil && device.ID != embeddedDeviceID {
			return Device{}, ErrDeviceNotFound
		}
		return device, err
	}, "Bearer")
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "private, no-store")
		if r.Host != addr.String() {
			http.NotFound(w, r)
			return
		}
		ordinary.ServeHTTP(w, r)
	})
	return config, connection, handler, nil
}
