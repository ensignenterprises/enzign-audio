package updater

import (
	"context"
	"os"
	"path/filepath"
)

// selfService is the updater's own service in the Compose file.
const selfService = "updater"

// ReplaceSelf returns a function that moves this container to the updater of a
// version. A container can't replace itself, so a short-lived one made from
// the new image does it: see Handoff.
func (c Compose) ReplaceSelf(source Source, verifier Verifier) func(context.Context, string) (bool, error) {
	return func(ctx context.Context, version string) (bool, error) {
		server, err := c.Image(ctx, service)
		if err != nil {
			return false, err
		}
		channel, err := channelOf(server.Name)
		if err != nil {
			return false, err
		}
		release, err := find(ctx, source, verifier, channel, "updater-"+version, updaterTitle)
		if err != nil {
			return false, err
		}
		own, err := c.Image(ctx, selfService)
		if err != nil || !newer(release.Version, own.Version) {
			return false, err
		}
		id, err := c.Pull(ctx, release.Ref())
		if err != nil {
			return false, err
		}
		if err := c.Tag(ctx, id, own.Name); err != nil {
			return false, err
		}
		self, err := os.Hostname()
		if err != nil {
			return false, err
		}
		_, err = c.docker(ctx, "run", "--detach", "--rm", "--volumes-from", self, "--network", "none",
			"--cap-drop", "ALL", "--cap-add", "DAC_OVERRIDE", "--security-opt", "no-new-privileges:true",
			id, "handoff", c.Project, c.Dir, own.ID)
		return err == nil, err
	}
}

// Handoff replaces the updater's container with one from its current image, and
// deletes the image it had before.
func (c Compose) Handoff(ctx context.Context, old string) error {
	if _, err := c.compose(ctx, "up", "--detach", "--no-deps", selfService); err != nil {
		return err
	}
	return c.Forget(ctx, old)
}

// LinkDir makes the Compose folder, mounted at mount, reachable under the path
// it has on the host.
func (c Compose) LinkDir(mount string) error {
	if there, err := os.Readlink(c.Dir); err == nil && there == mount {
		return nil // this container was restarted
	}
	if err := os.MkdirAll(filepath.Dir(c.Dir), 0o755); err != nil { //nolint:gosec // inside this container
		return err
	}
	return os.Symlink(mount, c.Dir)
}
