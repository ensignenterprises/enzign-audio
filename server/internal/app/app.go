// Package app wires feature packages into one HTTP handler.
// It is the only package allowed to depend on every feature (ADR 0003).
package app

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/netip"
	"path/filepath"
	"slices"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/ebooks"
	"github.com/ensignenterprises/enzign-audio/server/internal/favorites"
	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/media"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/filecache"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/voiceclean"
	"github.com/ensignenterprises/enzign-audio/server/internal/playlists"
	"github.com/ensignenterprises/enzign-audio/server/internal/profiles"
	"github.com/ensignenterprises/enzign-audio/server/internal/progress"
	"github.com/ensignenterprises/enzign-audio/server/internal/remote"
	"github.com/ensignenterprises/enzign-audio/server/internal/setup"
	"github.com/ensignenterprises/enzign-audio/server/internal/system"
	"github.com/ensignenterprises/enzign-audio/server/internal/updates"
	"github.com/ensignenterprises/enzign-audio/server/internal/uploads"
)

// APIBase is where the v1 contract is mounted.
const APIBase = "/api/v1"

// isLibraryList selects what apps show at once from their last visit. It is the
// same for everyone in the household and has no server paths. What someone
// searched for is not kept.
func isLibraryList(r *http.Request) bool {
	rest, ok := strings.CutPrefix(r.URL.Path, APIBase+"/library/")
	list, _, _ := strings.Cut(rest, "/")
	return ok && !r.URL.Query().Has("q") && slices.Contains([]string{"albums", "artists", "books", "music", "story-folders"}, list)
}

// coverCacheBytes holds the thumbnails of a few thousand albums.
const coverCacheBytes = 256 << 20

// api combines each feature's handlers into the generated interface.
// Add one embedded field per feature.
type api struct {
	*system.Handlers
	*ebooks.ShelfHandlers
	*library.HTTPHandlers
	*media.StreamingHandlers
	*remote.DeviceHandlers
	*profiles.ProfileHandlers
	*favorites.FavoriteHandlers
	*playlists.PlaylistHandlers
	*progress.ListeningHandlers
	*uploads.UploadHandlers
	*updates.UpdateHandlers
	*setup.PageHandlers
}

var _ apigen.StrictServerInterface = api{}

// App serves HTTP and owns the lifetime of background feature jobs.
type App struct {
	// Handler is the router for listeners that already authenticate the caller.
	http.Handler
	// LAN authenticates devices and serves the pairing exchange. Serve it with TLSConfig.
	LAN       http.Handler
	TLSConfig *tls.Config
	media     *media.Service
	library   *library.Service
	remote    *remote.Service
	setup     *setup.Service // nil inside an app
}

// Close stops remote access and background work, waiting up to the caller's
// deadline.
func (a *App) Close(ctx context.Context) error {
	if a.setup != nil {
		a.setup.Close()
	}
	return errors.Join(a.media.Close(ctx), a.remote.Close(ctx), a.library.Close(ctx))
}

// New builds the server's HTTP handler and starts background feature jobs.
func New(ctx context.Context, cfg config.Config, log *slog.Logger, database *db.DB, lanAddr netip.AddrPort) (*App, error) {
	return newApp(ctx, cfg, log, database, lanAddr, probe.Prober{Path: cfg.FFprobe, FFmpeg: cfg.FFmpeg}, "")
}

// newApp wires the features. A libraryDir means the engine runs inside an app:
// it keeps imported files there and has no FFmpeg (ADR 0020).
func newApp(ctx context.Context, cfg config.Config, log *slog.Logger, database *db.DB, lanAddr netip.AddrPort, prober library.Prober, libraryDir string) (*App, error) {
	var panel *setup.Service
	if libraryDir == "" {
		var err error
		if panel, err = setup.Open(ctx, database, cfg, log); err != nil {
			return nil, err
		}
		cfg = withSettings(cfg, panel.Settings())
	}
	household := profiles.New(database)
	if err := household.EnsureOwner(ctx, cfg.OwnerName); err != nil {
		return nil, fmt.Errorf("initialize local admin profile: %w", err)
	}
	devices := remote.New(database, remoteProfiles{household}, remote.Options{
		Enabled: cfg.Remote,
		Region:  remote.RelayRegion(cfg.Relay),
		Log:     log,
	})
	var tlsConfig *tls.Config
	if lanAddr.IsValid() {
		var err error
		tlsConfig, err = devices.EnableLAN(ctx, lanAddr)
		if err != nil {
			return nil, fmt.Errorf("initialize LAN TLS identity: %w", err)
		}
	}

	catalog, err := library.New(ctx, database, cfg.LibraryRoots, prober, cfg.LibraryWorkers, log)
	if err != nil {
		return nil, err
	}

	catalog.SetScanInterval(cfg.ScanInterval)

	uploader := uploads.New(uploadLibrary{catalog}, prober, uploads.Options{MemberUploads: cfg.MemberUploads, Log: log})
	trackURL := func(id string) string { return media.TrackURL(APIBase, id) }
	var streaming *media.Service
	if libraryDir != "" {
		catalog.KeepOnDevice(libraryDir)
		streaming = media.NewDirect(libraryTracks{catalog})
	} else {
		streaming = media.New(libraryTracks{catalog}, cfg.FFmpeg)
		streaming.ConfigureCache(ctx, cfg.DataDir, int64(cfg.TranscodeCacheMiB)<<20)
		if err := streaming.ConfigureHighQuality(ctx, filepath.Join(cfg.DataDir, "high-quality"), int64(cfg.HighQualityCacheMiB)<<20); err != nil {
			return nil, errors.Join(err, streaming.Close(ctx), catalog.Close(ctx))
		}
		voices := voiceclean.New(cfg.VoiceDenoiser, cfg.VoiceModel)
		if err := streaming.ConfigureVoice(ctx, voices, filepath.Join(cfg.DataDir, "voice"), int64(cfg.VoiceCacheMiB)<<20); err != nil {
			return nil, errors.Join(err, streaming.Close(ctx), catalog.Close(ctx))
		}
	}
	covers, err := filecache.Open(filepath.Join(cfg.DataDir, "covers"), coverCacheBytes)
	if err != nil {
		// Covers still work, made again for every request.
		log.Warn("cover thumbnails can't be kept", "error", err)
	}
	var capabilities []string
	if streaming.CleansVoices() {
		capabilities = append(capabilities, media.VoiceCapability)
	}
	sys := system.New(buildinfo.Name, buildinfo.Version, capabilities, database)
	shelf := ebooks.New(cfg.EbookDir, database)
	strict := apigen.NewStrictHandlerWithOptions(api{
		ShelfHandlers:     ebooks.NewHandlers(shelf),
		Handlers:          system.NewHandlers(sys),
		StreamingHandlers: media.NewHandlers(streaming),
		HTTPHandlers:      library.NewHandlers(catalog, APIBase, trackURL, cfg.FFmpeg, covers),
		ListeningHandlers: progress.NewHandlers(progress.New(database, progressItems{catalog}), trackURL),
		PlaylistHandlers:  playlists.NewHandlers(playlists.New(database, playlistTracks{catalog}), trackURL),
		DeviceHandlers:    remote.NewHandlers(devices),
		ProfileHandlers:   profiles.NewHandlers(household, devices),
		FavoriteHandlers:  favorites.NewHandlers(favorites.New(database, favoriteItems{catalog}), trackURL),
		UploadHandlers:    uploads.NewHandlers(uploader),
		UpdateHandlers:    updates.NewHandlers(updates.New(cfg.Updater, buildinfo.Version)),
		PageHandlers:      setup.NewHandlers(panel),
	}, []apigen.StrictMiddlewareFunc{media.PlaybackRequest}, apigen.StrictHTTPServerOptions{
		RequestErrorHandlerFunc:  httpx.BadRequest,
		ResponseErrorHandlerFunc: httpx.InternalError,
	})

	mux := http.NewServeMux()
	apigen.HandlerWithOptions(strict, apigen.StdHTTPServerOptions{
		BaseURL:          APIBase,
		BaseRouter:       mux,
		ErrorHandlerFunc: httpx.BadRequest,
	})
	routes := limitBodies(httpx.ProblemOnUnmatched(mux))
	if libraryDir == "" { // Inside an app nothing crosses a network.
		routes = httpx.CompressJSON(httpx.TagJSON(routes, isLibraryList))
	}
	handler := httpx.LogRequests(log, routes)
	if panel != nil {
		connectSetup(panel, catalog, uploader, shelf, devices)
		if err := devices.NoteHome(ctx); err != nil {
			return nil, errors.Join(err, streaming.Close(ctx), catalog.Close(ctx))
		}
	}
	if err := devices.Serve(ctx, handler); err != nil {
		return nil, errors.Join(err, streaming.Close(ctx), catalog.Close(ctx))
	}
	return &App{Handler: handler, LAN: devices.LANHandler(handler), TLSConfig: tlsConfig, library: catalog, remote: devices, media: streaming, setup: panel}, nil
}
