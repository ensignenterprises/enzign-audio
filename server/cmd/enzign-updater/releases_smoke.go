//go:build unix && smoke

package main

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/updater"
)

// releases trusts whatever tests/deploy/updater.sh puts in its own registry.
// Published images are never built with this tag.
func releases(string) (updater.Source, updater.Verifier) {
	return updater.NewRegistry(), unsigned{}
}

type unsigned struct{}

func (unsigned) Verify(context.Context, string, string) error { return nil }
