//go:build unix && !smoke

package main

import "github.com/ensignenterprises/enzign-audio/server/internal/updater"

func releases(home string) (updater.Source, updater.Verifier) {
	return updater.NewRegistry(), updater.Cosign{Home: home}
}
