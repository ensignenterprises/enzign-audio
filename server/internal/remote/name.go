package remote

import (
	"context"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
)

// normalizeDeviceName trims name and reports whether it can be stored:
// valid UTF-8, 1 to 64 characters and no control characters.
func normalizeDeviceName(name string) (string, bool) {
	name = strings.TrimSpace(name)
	if name == "" || !utf8.ValidString(name) || utf8.RuneCountInString(name) > 64 {
		return name, false
	}
	return name, !strings.ContainsFunc(name, unicode.IsControl)
}

func requireAdmin(ctx context.Context) error {
	if !caller.From(ctx).IsAdmin() {
		return ErrAdminRequired
	}
	return nil
}
