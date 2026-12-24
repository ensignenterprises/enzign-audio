package updater

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"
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
	raw, err := c.ask(ctx, container, "/api/v1/system/info")
	if err != nil {
		return err
	}
	var info struct {
		Version string `json:"version"`
	}
	if err := json.Unmarshal(raw, &info); err != nil {
		return err
	}
	if version != "" && info.Version != version {
		return fmt.Errorf("the server says it is version %q, not %q", info.Version, version)
	}
	if _, err := c.ask(ctx, container, "/api/v1/library/albums?limit=1"); err != nil {
		return fmt.Errorf("read the library: %w", err)
	}
	if playable && !c.plays(ctx, container) {
		return errors.New("the server can't send audio")
	}
	return nil
}

// Playable reports whether the running server can send part of a track. An
// empty library or an unplugged disk is no reason to refuse a new version, so
// the trial only has to play what the old version could.
func (c Compose) Playable(ctx context.Context) bool {
	id, err := c.container(ctx, service)
	return err == nil && id != "" && c.plays(ctx, id)
}

func (c Compose) plays(ctx context.Context, container string) bool {
	raw, err := c.ask(ctx, container, "/api/v1/library/music?limit=1")
	if err != nil {
		return false
	}
	var list struct {
		Items []struct {
			MediaURL string `json:"mediaUrl"`
		} `json:"items"`
	}
	if json.Unmarshal(raw, &list) != nil || len(list.Items) == 0 || !strings.HasPrefix(list.Items[0].MediaURL, "/api/v1/") {
		return false
	}
	code, err := c.ask(ctx, container, list.Items[0].MediaURL,
		"--range", "0-0", "--output", "/dev/null", "--write-out", "%{http_code}")
	return err == nil && string(code) == "206"
}

// ask sends a GET to the server's admin socket from inside its container.
func (c Compose) ask(ctx context.Context, container, path string, flags ...string) ([]byte, error) {
	args := []string{"exec", container, "curl", "--fail", "--silent", "--show-error", "--max-time", "20",
		"--unix-socket", "/data/admin.sock"}
	return c.docker(ctx, append(append(args, flags...), "http://admin"+path)...)
}
