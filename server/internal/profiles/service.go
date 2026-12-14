// Package profiles manages local household profiles and roles.
package profiles

import (
	"context"
	"errors"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Role is a profile's household role.
type Role string

const (
	// Admin can administer the household.
	Admin Role = "admin"
	// Member is a regular household profile.
	Member Role = "member"
)

// Profile is a household identity stored on the server.
type Profile struct {
	ID          string
	DisplayName string
	Role        Role
	CreatedAt   time.Time
	UpdatedAt   time.Time
}

// Error is a profile operation error that callers can handle by kind.
type Error string

func (e Error) Error() string { return string(e) }

const (
	// ErrInvalidName means the display name cannot be stored.
	ErrInvalidName Error = "profile name must be valid text with 1 to 64 characters"
	// ErrInvalidRole means the role is neither admin nor member.
	ErrInvalidRole Error = "profile role must be admin or member"
	// ErrDuplicateName means a profile already has the display name.
	ErrDuplicateName Error = "profile name is already in use"
	// ErrNotFound means there is no profile with the requested ID.
	ErrNotFound Error = "profile not found"
	// ErrAdminRequired means a member cannot be added without an admin.
	ErrAdminRequired Error = "the first profile must be an admin"
	// ErrLastAdmin means the requested change would leave no admin.
	ErrLastAdmin Error = "cannot remove the last admin"
	// ErrForbidden means the caller is not an admin.
	ErrForbidden Error = "an admin is required"
	// ErrOwnProfile means a device tried to delete the profile it acts for.
	ErrOwnProfile Error = "a device cannot delete its own profile; use another admin device or the server command"
	// ErrNoProfile means the caller acts for no profile, as on the admin socket.
	ErrNoProfile Error = "this caller is not paired with a profile"
)

// Devices revokes the devices paired with a profile.
type Devices interface {
	RevokeProfile(ctx context.Context, profileID string) error
}

// Service manages profiles without exposing them over HTTP.
type Service struct{ store store }

// New returns a profile service backed by the server database.
func New(database *db.DB) *Service {
	return &Service{store: store{db: database}}
}

// List returns all profiles in display-name order.
func (s *Service) List(ctx context.Context) ([]Profile, error) {
	return s.store.list(ctx)
}

// Get returns the profile with the given opaque ID.
func (s *Service) Get(ctx context.Context, id string) (Profile, error) {
	return s.store.get(ctx, id)
}

// FindByName returns the profile whose display name matches name, ignoring
// case and Unicode spelling differences, as uniqueness does.
func (s *Service) FindByName(ctx context.Context, name string) (Profile, error) {
	name, ok := normalizeName(name)
	if !ok {
		return Profile{}, ErrNotFound
	}
	return s.store.getByKey(ctx, nameKey(name))
}

// Create adds a profile. An empty household can only start with an admin.
func (s *Service) Create(ctx context.Context, name string, role Role) (Profile, error) {
	name, valid := normalizeName(name)
	if !valid {
		return Profile{}, ErrInvalidName
	}
	if role != Admin && role != Member {
		return Profile{}, ErrInvalidRole
	}
	var p Profile
	err := s.store.write(ctx, func(tx writeTx) error {
		if role == Member {
			hasAdmin, err := tx.hasAdmin(ctx)
			if err != nil {
				return err
			}
			if !hasAdmin {
				return ErrAdminRequired
			}
		}
		var err error
		p, err = tx.insert(ctx, name, role)
		return err
	})
	if err != nil {
		return Profile{}, err
	}
	return p, nil
}

// Rename sets the display name of a profile.
func (s *Service) Rename(ctx context.Context, id, name string) (Profile, error) {
	name, valid := normalizeName(name)
	if !valid {
		return Profile{}, ErrInvalidName
	}
	return s.store.rename(ctx, id, name)
}

// SetRole changes a profile's role and preserves at least one admin.
func (s *Service) SetRole(ctx context.Context, id string, role Role) (Profile, error) {
	if role != Admin && role != Member {
		return Profile{}, ErrInvalidRole
	}
	var p Profile
	err := s.store.write(ctx, func(tx writeTx) error {
		if role == Member {
			if err := checkAdminRemoval(ctx, tx, id); err != nil {
				return err
			}
		}
		var err error
		p, err = tx.setRole(ctx, id, role)
		return err
	})
	if err != nil {
		return Profile{}, err
	}
	return p, nil
}

// Delete removes a profile and preserves at least one admin.
func (s *Service) Delete(ctx context.Context, id string) error {
	return s.store.write(ctx, func(tx writeTx) error {
		if err := checkAdminRemoval(ctx, tx, id); err != nil {
			return err
		}
		return tx.delete(ctx, id)
	})
}

// DeleteWithDevices checks that the profile can be deleted, revokes its
// devices so open connections close, then deletes the profile and, through
// foreign keys, everything it owns. If another admin change wins the race
// after the revoke, the devices stay revoked and the profile stays.
func (s *Service) DeleteWithDevices(ctx context.Context, id string, devices Devices) error {
	if _, err := s.store.get(ctx, id); err != nil {
		return err
	}
	if err := s.store.write(ctx, func(tx writeTx) error { return checkAdminRemoval(ctx, tx, id) }); err != nil {
		return err
	}
	if err := devices.RevokeProfile(ctx, id); err != nil {
		return err
	}
	return s.Delete(ctx, id)
}

// EnsureOwner creates the local admin if there are no profiles yet.
func (s *Service) EnsureOwner(ctx context.Context, name string) error {
	return s.store.write(ctx, func(tx writeTx) error {
		populated, err := tx.hasProfiles(ctx)
		if err != nil || populated {
			return err
		}
		name, valid := normalizeName(name)
		if !valid {
			return ErrInvalidName
		}
		_, err = tx.insert(ctx, name, Admin)
		return err
	})
}

// EnsureTx makes sure a profile with name exists inside tx, for an offline
// importer that writes a whole household in one transaction. tx must come
// from the server database opened with immediate transactions. A missing
// profile is created with role and createdAt. An existing one (matched as
// FindByName does) is reused and promoted to admin when role is Admin; it is
// never demoted. Like Create, a member needs an admin to exist first.
func EnsureTx(ctx context.Context, tx *db.Tx, name string, role Role, createdAt time.Time) (p Profile, created bool, err error) {
	name, valid := normalizeName(name)
	if !valid {
		return Profile{}, false, ErrInvalidName
	}
	if role != Admin && role != Member {
		return Profile{}, false, ErrInvalidRole
	}
	w := writeTx{tx: tx}
	p, err = w.getByKey(ctx, nameKey(name))
	switch {
	case err == nil && role == Admin && p.Role != Admin:
		p, err = w.setRole(ctx, p.ID, Admin)
		return p, false, err
	case err == nil:
		return p, false, nil
	case !errors.Is(err, ErrNotFound):
		return Profile{}, false, err
	}
	if role == Member {
		hasAdmin, err := w.hasAdmin(ctx)
		if err != nil {
			return Profile{}, false, err
		}
		if !hasAdmin {
			return Profile{}, false, ErrAdminRequired
		}
	}
	p, err = w.insertAt(ctx, name, role, createdAt)
	return p, err == nil, err
}

func checkAdminRemoval(ctx context.Context, tx writeTx, id string) error {
	lastAdmin, err := tx.isLastAdmin(ctx, id)
	if err != nil {
		return err
	}
	if lastAdmin {
		return ErrLastAdmin
	}
	return nil
}
