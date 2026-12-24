package updater

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const (
	// readyTimeout leaves time for a large database to migrate.
	readyTimeout = 10 * time.Minute
	readyPoll    = time.Second
	// maxRestarts is how often Docker may restart a server that keeps failing.
	maxRestarts = 2
)

// ready waits until the server in a container answers, then checks that it is
// the right version and can read its library and, if playable, its audio.
func (c Compose) ready(ctx context.Context, container, version string, playable bool) error {
	ctx, cancel := context.WithTimeout(ctx, readyTimeout)
	defer cancel()
	for {
		_, err := c.ask(ctx, container, "/api/v1/system/health")
		if err == nil {
			break
		}
		var state struct {
			Running  bool
			Restarts int
		}
		if err := c.inspect(ctx, "container", container,
			`{"Running":{{.State.Running}},"Restarts":{{.RestartCount}}}`, &state); err != nil {
			return err
		}
		if !state.Running && state.Restarts == 0 || state.Restarts > maxRestarts {
			return errors.New("the server stopped while starting")
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("the server did not answer in time: %w", ctx.Err())
		case <-time.After(readyPoll):
		}
	}
	got, err := c.version(ctx, container)
	if err != nil {
		return err
	}
	if version != "" && got != version {
		return fmt.Errorf("the server says it is version %q, not %q", got, version)
	}
	if _, err := c.ask(ctx, container, "/api/v1/library/albums?limit=1"); err != nil {
		return fmt.Errorf("read the library: %w", err)
	}
	if playable && !c.plays(ctx, container) {
		return errors.New("the server can't send audio")
	}
	return nil
}

// version asks a running server which version it is.
func (c Compose) version(ctx context.Context, container string) (string, error) {
	raw, err := c.ask(ctx, container, "/api/v1/system/info")
	if err != nil {
		return "", err
	}
	var info apigen.SystemInfo
	err = json.Unmarshal(raw, &info)
	return info.Version, err
}

// Playable reports whether the running server can send part of a track. An
// empty library or an unplugged disk is no reason to refuse a new version, so
// the trial only has to play what the old version could.
func (c Compose) Playable(ctx context.Context) bool {
	id, err := c.container(ctx, service)
	return err == nil && id != "" && c.plays(ctx, id)
}

// plays asks for the first byte of any song or story.
func (c Compose) plays(ctx context.Context, container string) bool {
	for _, kind := range []apigen.LibraryKind{apigen.LibraryKindMusic, apigen.LibraryKindSpoken} {
		raw, err := c.ask(ctx, container, "/api/v1/library/music?limit=1&kind="+string(kind))
		if err != nil {
			return false
		}
		var page apigen.LibraryMusicPage
		if json.Unmarshal(raw, &page) != nil || len(page.Items) == 0 {
			continue
		}
		address := page.Items[0].Track.MediaUrl
		if !strings.HasPrefix(address, "/api/v1/") {
			return false
		}
		code, err := c.ask(ctx, container, address, "--range", "0-0", "--output", "/dev/null", "--write-out", "%{http_code}")
		return err == nil && string(code) == "206"
	}
	return false
}

// ask sends a GET to the server's admin socket from inside its container.
func (c Compose) ask(ctx context.Context, container, path string, flags ...string) ([]byte, error) {
	args := []string{"exec", container, "curl", "--fail", "--silent", "--show-error", "--max-time", "20",
		"--unix-socket", "/data/admin.sock"}
	return c.docker(ctx, append(append(args, flags...), "http://admin"+path)...)
}
