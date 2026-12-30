// Package remote pairs apps with household profiles over HTTPS and tailcat
// (ADR 0006). It is the only server package that uses tailcat.
package remote

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"sync"
	"time"

	"tailscale.com/tailcfg"
	"tailscale.com/types/key"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Device is an app paired with a profile.
type Device struct {
	ID        string
	ProfileID string
	Name      string
	PairedAt  time.Time
	// Key is the device's tailcat key, zero for a home-only device.
	Key key.NodePublic
	// Approved is false while a device paired over tailcat waits for an
	// admin (ADR 0015). A pending device can reach the server only to learn
	// that it is pending.
	Approved bool
}

// Fingerprint is the device's short key code, empty for a home-only device.
func (d Device) Fingerprint() string { return Fingerprint(d.Key) }

// Error is a remote-access error that callers can handle by kind.
type Error string

func (e Error) Error() string { return string(e) }

const (
	// ErrAdminRequired means the caller is not an admin.
	ErrAdminRequired Error = "an admin is required"
	// ErrLANUnavailable means there is no LAN pairing address.
	ErrLANUnavailable Error = "home-network pairing is unavailable"
	// ErrProfileNotFound means no profile matches the request.
	ErrProfileNotFound Error = "profile not found"
	// ErrTooManyPairings means too many pairing codes are active.
	ErrTooManyPairings Error = "too many pairing codes are active"
	// ErrUnavailable means tailcat could not start, usually for lack of a relay.
	ErrUnavailable Error = "remote access is unavailable"
	// ErrDeviceNotFound means there is no device with the requested ID.
	ErrDeviceNotFound Error = "device not found"
	// ErrInvalidDeviceName means the device name cannot be stored.
	ErrInvalidDeviceName Error = "device name must be valid text with 1 to 64 characters"
	// ErrInvalidCode means the pairing code is wrong, used or expired.
	ErrInvalidCode Error = "pairing code is invalid or expired"
	// ErrNotPairingAddress means redeem was called outside a pairing address.
	ErrNotPairingAddress Error = "pairing codes are redeemed on the pairing address"
	// ErrAlreadyPaired means the device's key is bound already.
	ErrAlreadyPaired Error = "this device is already paired"
	// ErrInvalidLifetime means a pairing code's requested lifetime is not allowed.
	ErrInvalidLifetime Error = "remote pairing codes last 5 to 1440 minutes; home-only codes last 5"
)

// PendingTTL is how long a device paired over tailcat may wait for approval
// before it is removed.
const PendingTTL = 24 * time.Hour

// Profiles is what remote needs to know about household profiles.
type Profiles interface {
	// FindByName returns the ID of the profile named name, or ErrProfileNotFound.
	FindByName(ctx context.Context, name string) (id string, err error)
	// IsAdmin reports whether the profile is an admin, or ErrProfileNotFound.
	IsAdmin(ctx context.Context, profileID string) (bool, error)
}

// Options configures remote access.
type Options struct {
	// Enabled turns remote access on. When off, all pairing uses HTTPS.
	Enabled bool
	// Region is a custom relay. Nil uses the public relays.
	Region *tailcfg.DERPRegion
	// Log receives service events. Tailcat internals go to it at debug level.
	Log *slog.Logger
}

// Service manages paired devices, pairing codes and the tailcat listeners.
type Service struct {
	store    store
	profiles Profiles
	opts     Options
	log      *slog.Logger
	lan      lanEndpoint // set before Serve

	startMu sync.Mutex // serializes starting the main node

	mu       sync.Mutex
	handler  http.Handler
	grants   grants
	node     *node
	sessions map[*session]struct{}
	closed   bool
	life     context.Context // canceled by Close
	cancel   context.CancelFunc
	run      context.Context // canceled by Close and by Configure
	stopRun  context.CancelFunc
	wg       sync.WaitGroup
}

// New returns a service. Call Serve to start accepting paired devices.
func New(database *db.DB, profiles Profiles, opts Options) *Service {
	if opts.Log == nil {
		opts.Log = slog.New(slog.DiscardHandler)
	}
	life, cancel := context.WithCancel(context.Background())
	run, stopRun := context.WithCancel(life)
	return &Service{
		store:    store{db: database},
		profiles: profiles,
		opts:     opts,
		log:      opts.Log,
		sessions: map[*session]struct{}{},
		life:     life,
		cancel:   cancel,
		run:      run,
		stopRun:  stopRun,
	}
}

// Serve sets the API handler that paired devices reach. With a remote-capable
// device, it starts tailcat in the background and retries failures.
func (s *Service) Serve(ctx context.Context, api http.Handler) error {
	s.mu.Lock()
	s.handler = api
	run := s.run
	s.mu.Unlock()
	return s.startIfPaired(ctx, run)
}

// startIfPaired starts tailcat in the background if remote access is on and
// a device needs it. It does nothing once run is over.
func (s *Service) startIfPaired(ctx context.Context, run context.Context) error {
	paired, err := s.store.hasRemoteDevices(ctx)
	if err != nil || !paired {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.opts.Enabled && s.handler != nil && run.Err() == nil {
		s.wg.Go(func() { s.keepStarting(run) })
	}
	return nil
}

func (s *Service) keepStarting(run context.Context) {
	delay := 5 * time.Second
	for {
		ctx, cancel := context.WithTimeout(run, time.Minute)
		_, err := s.ensureNode(ctx)
		cancel()
		if err == nil || run.Err() != nil {
			return
		}
		s.log.Warn("remote access could not start; retrying", "error", err, "retry", delay)
		select {
		case <-run.Done():
			return
		case <-time.After(delay):
		}
		delay = min(delay*2, 5*time.Minute)
	}
}

// List returns all paired devices, pending ones included. It requires an admin.
func (s *Service) List(ctx context.Context) ([]Device, error) {
	if err := requireAdmin(ctx); err != nil {
		return nil, err
	}
	return s.store.listDevices(ctx, time.Now())
}

// Approve lets a pending device use the server. It requires an admin.
func (s *Service) Approve(ctx context.Context, id string) error {
	if err := requireAdmin(ctx); err != nil {
		return err
	}
	if err := s.store.approveDevice(ctx, id, time.Now()); err != nil {
		return err
	}
	s.log.Info("device approved", "device", id)
	return nil
}

// Revoke removes a device, then disconnects it and closes its connections.
// It requires an admin.
func (s *Service) Revoke(ctx context.Context, id string) error {
	if err := requireAdmin(ctx); err != nil {
		return err
	}
	return s.revoke(ctx, id)
}

// RevokeProfile revokes every device paired with a profile. The caller has
// already checked that it may delete the profile.
func (s *Service) RevokeProfile(ctx context.Context, profileID string) error {
	ids, err := s.store.profileDevices(ctx, profileID)
	if err != nil {
		return err
	}
	for _, id := range ids {
		if err := s.revoke(ctx, id); err != nil && !errors.Is(err, ErrDeviceNotFound) {
			return err
		}
	}
	return nil
}

func (s *Service) revoke(ctx context.Context, id string) error {
	k, err := s.store.deleteDevice(ctx, id)
	if err != nil {
		return err
	}
	s.grants.revoke(id)
	s.log.Info("device revoked", "device", id)
	// Deleting first makes AllowClient reject the key before it is dropped.
	s.mu.Lock()
	n := s.node
	s.mu.Unlock()
	if n != nil && !k.IsZero() {
		self := caller.From(ctx).DeviceID == id
		n.disconnect(k, self, func(k key.NodePublic) bool {
			ctx, cancel := context.WithTimeout(s.life, 5*time.Second)
			defer cancel()
			_, err := s.store.deviceByKey(ctx, k)
			return err == nil
		})
	}
	return nil
}

// Close stops pairing and remote access, waiting up to ctx's deadline for
// requests on the main listener to finish.
func (s *Service) Close(ctx context.Context) error {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return nil
	}
	s.closed = true
	s.cancel()
	sessions := s.sessions
	s.sessions = nil
	s.mu.Unlock()

	for sess := range sessions {
		sess.close()
	}
	// Starting the node holds startMu; once we hold it, none is in progress.
	s.startMu.Lock()
	s.mu.Lock()
	n := s.node
	s.mu.Unlock()
	s.startMu.Unlock()
	var err error
	if n != nil {
		err = n.close(ctx)
	}
	s.wg.Wait()
	return err
}
