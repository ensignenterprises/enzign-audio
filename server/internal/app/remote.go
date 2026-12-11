package app

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/profiles"
	"github.com/ensignenterprises/enzign-audio/server/internal/remote"
)

// remoteProfiles gives the remote feature read access to profiles.
type remoteProfiles struct{ profiles *profiles.Service }

func (a remoteProfiles) FindByName(ctx context.Context, name string) (string, error) {
	p, err := a.profiles.FindByName(ctx, name)
	if errors.Is(err, profiles.ErrNotFound) {
		return "", remote.ErrProfileNotFound
	}
	return p.ID, err
}

func (a remoteProfiles) IsAdmin(ctx context.Context, id string) (bool, error) {
	p, err := a.profiles.Get(ctx, id)
	if errors.Is(err, profiles.ErrNotFound) {
		return false, remote.ErrProfileNotFound
	}
	return p.Role == profiles.Admin, err
}

// LocalAdmin serves h with every request acting as the local administrator.
// Use it only for the private admin socket (ADR 0012).
func LocalAdmin(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h.ServeHTTP(w, r.WithContext(caller.With(r.Context(), caller.Caller{Kind: caller.LocalAdmin})))
	})
}
