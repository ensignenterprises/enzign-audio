package app

import (
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/household"
)

// issueToken issues a device credential and returns it, the way the local
// CLI delivers it.
func issueToken(t *testing.T, svc *household.Service, profileID, name string) (string, error) {
	t.Helper()
	var token string
	err := svc.IssueDevice(t.Context(), profileID, name, func(issued string) error {
		token = issued
		return nil
	})
	return token, err
}
