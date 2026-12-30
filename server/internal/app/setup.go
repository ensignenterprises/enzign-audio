package app

import (
	"context"
	"log/slog"
	"net/netip"
	"time"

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

// homeCheck is how often a server that finds its own address looks again.
const homeCheck = 30 * time.Second

// FollowHome keeps the advertised home address up to date until ctx ends.
// find returns the current one, or false without a network.
func (a *App) FollowHome(ctx context.Context, log *slog.Logger, port uint16, find func() (netip.Addr, bool)) {
	ticker := time.NewTicker(homeCheck)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
		if err := a.moveHome(ctx, port, find); err != nil && ctx.Err() == nil {
			log.Warn("the home address could not be updated", "error", err)
		}
	}
}

func (a *App) moveHome(ctx context.Context, port uint16, find func() (netip.Addr, bool)) error {
	addr, ok := find()
	if !ok {
		addr = netip.AddrFrom4([4]byte{127, 0, 0, 1}) // the page then says that phones can't connect
	}
	to := netip.AddrPortFrom(addr, port)
	if now, _ := a.remote.HomeAddress(); now != "https://"+to.String() {
		if err := a.remote.MoveHome(ctx, to); err != nil {
			return err
		}
	}
	return a.remote.NoteHome(ctx)
}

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
		Library: catalog, CanKeepAwake: awake.Supported, Apply: apply,
		HomeAddress: devices.HomeAddress, HomeMoved: devices.HomeMoved, HomeMoveSeen: devices.HomeMoveSeen,
	})
}
