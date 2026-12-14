// Package caller records who made an HTTP request (ADR 0012). The listener
// that accepted the connection decides; handlers only read it.
package caller

import "context"

// Kind says how the request reached the server.
type Kind int

const (
	// Anonymous is the default when no caller has been authenticated.
	Anonymous Kind = iota
	// LocalAdmin requests arrive on the private admin socket.
	LocalAdmin
	// Device requests come from a paired app over HTTPS or tailcat.
	Device
	// Pairing requests come from an app on a pairing-only tailcat address.
	Pairing
)

// Caller identifies the requester.
type Caller struct {
	Kind Kind
	// DeviceID and ProfileID are set for Device callers.
	DeviceID  string
	ProfileID string
	// Admin reports whether a Device caller's profile is an admin.
	Admin bool
}

type key struct{}

// With returns ctx carrying c.
func With(ctx context.Context, c Caller) context.Context {
	return context.WithValue(ctx, key{}, c)
}

// From returns the caller in ctx, or an Anonymous caller.
func From(ctx context.Context) Caller {
	c, _ := ctx.Value(key{}).(Caller)
	return c
}

// IsAdmin reports whether the caller may administer the household.
func (c Caller) IsAdmin() bool {
	return c.Kind == LocalAdmin || (c.Kind == Device && c.Admin)
}

// Profile returns the profile a paired device acts for. Other callers, such
// as the admin socket, have none.
func (c Caller) Profile() (string, bool) {
	return c.ProfileID, c.Kind == Device && c.ProfileID != ""
}
