package httpx

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

type profileKey struct{}

// WithProfile attaches the authenticated profile to a request context.
func WithProfile(ctx context.Context, profile apigen.Profile) context.Context {
	return context.WithValue(ctx, profileKey{}, profile)
}

// ProfileFromContext returns the current profile for an authenticated request.
func ProfileFromContext(ctx context.Context) (apigen.Profile, bool) {
	profile, ok := ctx.Value(profileKey{}).(apigen.Profile)
	return profile, ok
}
