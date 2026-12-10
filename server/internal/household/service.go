// Package household owns profiles, roles and device credentials.
package household

import (
	"context"
	"crypto/rand"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type invalidInput string

func (e invalidInput) Error() string { return string(e) }

type notFound string

func (e notFound) Error() string { return string(e) + " does not exist." }

type lastAdmin struct{}

func (lastAdmin) Error() string {
	return "The household must retain at least one administrator with an active device credential."
}

type alreadyInitialized struct{}

func (alreadyInitialized) Error() string { return "the household already has a profile" }

// InvalidCredential indicates a missing, unknown or revoked device credential.
type InvalidCredential struct{}

func (InvalidCredential) Error() string { return "a valid device credential is required" }

// AdminRequired indicates that the request no longer has administrator access.
type AdminRequired struct{}

func (AdminRequired) Error() string { return "an active administrator credential is required" }

// Service manages the household's identities.
type Service struct {
	store store
	now   func() time.Time
}

// New builds the household service on the server database.
func New(database *db.DB) *Service {
	return &Service{store: store{database}, now: time.Now}
}

// CreateFirstAdmin commits the first profile and its device only after the
// caller successfully delivers the credential.
func (s *Service) CreateFirstAdmin(ctx context.Context, name, deviceName string, deliver func(string) error) error {
	profile, err := newProfile(name, apigen.Admin)
	if err != nil {
		return err
	}
	device, token, err := newCredential(profile.Id, deviceName)
	if err != nil {
		return err
	}
	return s.store.bootstrap(ctx, profile, device, func() error { return deliver(token) })
}

// IssueDevice commits a device for an existing profile only after the caller
// successfully delivers the credential.
func (s *Service) IssueDevice(ctx context.Context, profileID, name string, deliver func(string) error) error {
	device, token, err := newCredential(profileID, name)
	if err != nil {
		return err
	}
	return s.store.issueDevice(ctx, device, func() error { return deliver(token) })
}

func (s *Service) createProfile(ctx context.Context, input apigen.CreateProfile) (apigen.Profile, error) {
	profile, err := newProfile(input.DisplayName, input.Role)
	if err != nil {
		return apigen.Profile{}, err
	}
	return profile, s.store.createProfile(ctx, profile)
}

func (s *Service) updateProfile(ctx context.Context, id string, input apigen.UpdateProfile) (apigen.Profile, error) {
	if input.DisplayName == nil && input.Role == nil {
		return apigen.Profile{}, invalidInput("Provide a display name or role.")
	}
	if input.DisplayName != nil {
		name := strings.TrimSpace(*input.DisplayName)
		if err := validateName(name); err != nil {
			return apigen.Profile{}, err
		}
		input.DisplayName = &name
	}
	if input.Role != nil && !input.Role.Valid() {
		return apigen.Profile{}, invalidInput("Role must be admin or member.")
	}
	return s.store.updateProfile(ctx, id, input)
}

func (s *Service) deleteProfile(ctx context.Context, id string) error {
	return s.store.deleteProfile(ctx, id)
}

func (s *Service) revokeDevice(ctx context.Context, id string) error {
	return s.store.revokeDevice(ctx, id, s.now().Unix())
}

// ListProfiles returns profile IDs, names and roles for local maintenance.
func (s *Service) ListProfiles(ctx context.Context) ([]apigen.Profile, error) {
	return listProfiles(ctx, s.store.db)
}

// ListDevices returns device metadata for local maintenance.
func (s *Service) ListDevices(ctx context.Context) ([]apigen.Device, error) {
	return listDevices(ctx, s.store.db)
}

func newProfile(name string, role apigen.ProfileRole) (apigen.Profile, error) {
	name = strings.TrimSpace(name)
	if err := validateName(name); err != nil {
		return apigen.Profile{}, err
	}
	if !role.Valid() {
		return apigen.Profile{}, invalidInput("Role must be admin or member.")
	}
	return apigen.Profile{Id: rand.Text(), DisplayName: name, Role: role}, nil
}

func validateName(name string) error {
	if name == "" || !utf8.ValidString(name) || utf8.RuneCountInString(name) > 100 {
		return invalidInput("Name must contain 1 to 100 characters.")
	}
	if strings.IndexFunc(name, unicode.IsControl) >= 0 {
		return invalidInput("Name must not contain control characters.")
	}
	return nil
}
