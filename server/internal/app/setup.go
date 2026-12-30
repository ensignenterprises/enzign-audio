package app

import (
	"context"

	"github.com/ensignenterprises/enzign-audio/server/internal/ebooks"
	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/awake"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/remote"
	"github.com/ensignenterprises/enzign-audio/server/internal/setup"
	"github.com/ensignenterprises/enzign-audio/server/internal/uploads"
)

// UseSetupPage turns the setup page on. Call it before serving requests.
func (a *App) UseSetupPage(page setup.Page) { a.setup.UsePage(page, a.Handler) }

// withSettings replaces start-up defaults with what was chosen on the setup page.
func withSettings(cfg config.Config, chosen setup.Settings) config.Config {
	cfg.Remote, cfg.Relay = chosen.AwayFromHome, chosen.Relay
	cfg.MemberUploads, cfg.EbookDir = chosen.MemberUploads, chosen.EbookFolder
	return cfg
}

// connectSetup lets the setup page show the library and change the features
// while they run.
func connectSetup(panel *setup.Service, catalog *library.Service, uploader *uploads.Service, shelf *ebooks.Service, devices *remote.Service) {
	if panel.Settings().KeepAwake {
		awake.Keep(true)
	}
	apply := func(ctx context.Context, from, to setup.Settings) error {
		if to.AwayFromHome != from.AwayFromHome || to.Relay != from.Relay {
			// First, because the rest can't fail.
			if err := devices.Configure(ctx, to.AwayFromHome, remote.RelayRegion(to.Relay)); err != nil {
				return err
			}
		}
		uploader.AllowMembers(to.MemberUploads)
		shelf.SetFolder(to.EbookFolder)
		if to.KeepAwake != from.KeepAwake {
			awake.Keep(to.KeepAwake)
		}
		return nil
	}
	panel.Connect(setup.Host{
		Library: catalog, CanKeepAwake: awake.Supported, HomeAddress: devices.HomeAddress(), Apply: apply,
	})
}
