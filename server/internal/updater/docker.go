package updater

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"strings"
	"time"
)

const (
	programPath  = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
	titleLabel   = "org.opencontainers.image.title"
	versionLabel = "org.opencontainers.image.version"
	projectLabel = "com.docker.compose.project"
	folderLabel  = "com.docker.compose.project.working_dir"
	service      = "server"
	// commandTimeout ends a Docker command that hangs, such as a download that
	// stalls, and still leaves time for a slow connection.
	commandTimeout = 30 * time.Minute
)

// Compose drives the Compose project this updater belongs to.
type Compose struct {
	// Project is the Compose project's name, and Dir its folder on the host.
	// Dir must exist under the same path here, so containers get the same
	// labels and mounts as when someone runs Compose on the host.
	Project, Dir string
	// Home is a writable folder for the Docker client.
	Home string
}

// FindCompose works out the project from the container this process runs in.
func FindCompose(ctx context.Context, home string) (Compose, error) {
	self, err := os.Hostname()
	if err != nil {
		return Compose{}, err
	}
	c := Compose{Home: home}
	var labels map[string]string
	if err := c.inspect(ctx, "container", self, "{{json .Config.Labels}}", &labels); err != nil {
		return Compose{}, fmt.Errorf("find this container: %w", err)
	}
	c.Project, c.Dir = labels[projectLabel], labels[folderLabel]
	if c.Project == "" || c.Dir == "" {
		return Compose{}, errors.New("this container was not started by Docker Compose")
	}
	return c, nil
}

// docker runs the Docker client. It gets no other environment, because Compose
// prefers exported variables over .env.
func (c Compose) docker(ctx context.Context, args ...string) ([]byte, error) {
	limited, cancel := context.WithTimeout(ctx, commandTimeout)
	defer cancel()
	cmd := exec.CommandContext(limited, "docker", args...) //nolint:gosec // fixed commands with verified names
	cmd.Env = []string{"PATH=" + programPath, "HOME=" + c.Home}
	if c.Dir != "" {
		cmd.Dir = c.Dir
		cmd.Env = append(cmd.Env, "PWD="+c.Dir)
	}
	var out, errs bytes.Buffer
	cmd.Stdout, cmd.Stderr = &out, &errs
	if err := cmd.Run(); err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, fmt.Errorf("docker %s: %w: %s", args[0], errors.Join(err, limited.Err()), lastLine(errs.Bytes()))
	}
	return bytes.TrimSpace(out.Bytes()), nil
}

func (c Compose) compose(ctx context.Context, args ...string) ([]byte, error) {
	return c.docker(ctx, append([]string{"compose", "--project-name", c.Project, "--progress", "quiet"}, args...)...)
}

func (c Compose) inspect(ctx context.Context, kind, name, format string, into any) error {
	raw, err := c.docker(ctx, kind, "inspect", "--format", format, name)
	if err != nil {
		return err
	}
	return json.Unmarshal(raw, into)
}

// container returns the ID of a service's container, or "" without one. Compose
// would also list one-off containers, such as the trial.
func (c Compose) container(ctx context.Context, service string) (string, error) {
	out, err := c.docker(ctx, "ps", "--all", "--quiet", "--no-trunc", "--filter", "label="+projectLabel+"="+c.Project,
		"--filter", "label=com.docker.compose.service="+service, "--filter", "label=com.docker.compose.oneoff=False")
	id, _, _ := strings.Cut(string(out), "\n")
	return id, err
}

var errNoContainer = errors.New("updater: this service has no container")

// Image is an image on this host.
type Image struct {
	ID string
	// Name is what the Compose file calls it.
	Name string
	// Version is empty for an image built without one.
	Version string
}

// settings is what the Compose file now says about a service.
type settings struct {
	Image   string `json:"image"`
	Restart string `json:"restart"`
}

func (c Compose) settings(ctx context.Context, service string) (settings, error) {
	raw, err := c.compose(ctx, "config", "--format", "json")
	if err != nil {
		return settings{}, err
	}
	var project struct {
		Services map[string]settings `json:"services"`
	}
	err = json.Unmarshal(raw, &project)
	return project.Services[service], err
}

// Image returns the image a service's container was made from. It fails if the
// Compose file now names another one, because an update would then also apply a
// change that nobody asked it to.
func (c Compose) Image(ctx context.Context, service string) (Image, error) {
	id, err := c.container(ctx, service)
	if err != nil {
		return Image{}, err
	}
	if id == "" {
		return Image{}, fmt.Errorf("%w: %s", errNoContainer, service)
	}
	var found []string
	if err := c.inspect(ctx, "container", id, `[{{json .Image}},{{json .Config.Image}}]`, &found); err != nil {
		return Image{}, err
	}
	image := Image{ID: found[0], Name: found[1]}
	now, err := c.settings(ctx, service)
	if err != nil {
		return Image{}, err
	}
	if now.Image != image.Name {
		return Image{}, fmt.Errorf("service %s runs %s but is set to %s: run docker compose up -d first", service, image.Name, now.Image)
	}
	var labels map[string]string
	if err := c.inspect(ctx, "image", image.ID, "{{json .Config.Labels}}", &labels); err != nil {
		return Image{}, err
	}
	image.Version = labels[versionLabel]
	return image, nil
}

// Pull downloads exactly ref and returns its local ID.
func (c Compose) Pull(ctx context.Context, ref string) (string, error) {
	if _, err := c.docker(ctx, "pull", "--quiet", ref); err != nil {
		return "", err
	}
	var id string
	err := c.inspect(ctx, "image", ref, "{{json .Id}}", &id)
	return id, err
}

// Tag gives an image a local name, taking it from the image that had it.
func (c Compose) Tag(ctx context.Context, id, name string) error {
	_, err := c.docker(ctx, "tag", id, name)
	return err
}

// Forget deletes an image unless a container uses it.
func (c Compose) Forget(ctx context.Context, id string) error {
	_, err := c.docker(ctx, "image", "rm", "--force", id)
	return err
}

// LastStart identifies the server's container and when it last started. It is
// different after any start, whoever caused it.
func (c Compose) LastStart(ctx context.Context) (string, error) {
	id, err := c.container(ctx, service)
	if err != nil || id == "" {
		return "", err
	}
	out, err := c.docker(ctx, "container", "inspect", "--format", "{{.Id}} {{.State.StartedAt}}", id)
	return string(out), err
}

// Keep points the server's image name at the image its container has, so that
// docker compose up doesn't replace it.
func (c Compose) Keep(ctx context.Context) error {
	id, err := c.container(ctx, service)
	if err != nil || id == "" {
		return err
	}
	var found []string
	if err := c.inspect(ctx, "container", id, `[{{json .Image}},{{json .Config.Image}}]`, &found); err != nil {
		return err
	}
	return c.Tag(ctx, found[0], found[1])
}

// Stop stops the server and keeps its container. Docker must not start it again
// by itself, as it otherwise does after a reboot, until Start.
func (c Compose) Stop(ctx context.Context) error {
	id, err := c.container(ctx, service)
	if err != nil {
		return err
	}
	if id != "" {
		if _, err := c.docker(ctx, "update", "--restart", "no", id); err != nil {
			return err
		}
	}
	_, err = c.compose(ctx, "stop", service)
	return err
}

// Backup copies the stopped server's database to file, a path in its container.
// A server that never made a backup has no folder for it yet. It fails if
// someone started the server again, because the copy would miss what they do.
func (c Compose) Backup(ctx context.Context, file string) error {
	id, err := c.container(ctx, service)
	if err != nil {
		return err
	}
	if id != "" {
		var running bool
		if err := c.inspect(ctx, "container", id, "{{.State.Running}}", &running); err != nil {
			return err
		}
		if running {
			return errors.New("someone started the server again")
		}
	}
	_, err = c.compose(ctx, "run", "--rm", "--no-deps", "-T", "--entrypoint", "sh", service, "-c",
		`mkdir -p -m 700 "${1%/*}" && exec enzign-audio backup "$1"`, "sh", file)
	return err
}

// Restore puts a backup back into the stopped server. The database it replaces
// becomes backups/undone-update.db, and takes the place of an earlier one.
func (c Compose) Restore(ctx context.Context, file string) error {
	_, err := c.compose(ctx, "run", "--rm", "--no-deps", "-T", "--entrypoint", "sh", service, "-c", `
cd /data || exit
seen=" $(echo enzign-audio.db*.before-restore-*) "
# A server that the job at boot started may hold the database for a moment,
# again and again, until it finds one that it can read.
for try in 1 2 3 4 5 6 7 8 9 10; do
  enzign-audio restore "$1" && break
  [ "$try" != 10 ] || exit 1
  sleep 1
done
rm -f backups/undone-update.db*
for f in enzign-audio.db*.before-restore-*; do
  case "$seen" in *" $f "*) continue ;; esac
  name=${f%.before-restore-*}
  mv "$f" "backups/undone-update${name#enzign-audio}" || true
done`, "sh", file)
	return err
}

// PruneBackups keeps the newest three backups made before updates. Their names
// sort by time.
func (c Compose) PruneBackups(ctx context.Context) error {
	id, err := c.container(ctx, service)
	if err != nil {
		return err
	}
	_, err = c.docker(ctx, "exec", id, "sh", "-c",
		`ls -1r "$1"*.db | tail -n +4 | while IFS= read -r old; do rm -f -- "$old"; done`, "sh", backupPrefix)
	return err
}

// trial names the container that tries a new version out.
func (c Compose) trial() string { return c.Project + "-trial" }

// Trial starts the server's image out of everyone's reach: a one-off container
// publishes no ports, and remote access is off. It returns once the server
// answers as version and can read the library.
func (c Compose) Trial(ctx context.Context, version string, playable bool) error {
	if err := c.EndTrial(ctx); err != nil {
		return err
	}
	if _, err := c.compose(ctx, "run", "--detach", "--no-deps", "--name", c.trial(),
		"--env", "ENZIGN_AUDIO_REMOTE=false", service); err != nil {
		return err
	}
	return errors.Join(c.ready(ctx, c.trial(), version, playable), c.EndTrial(ctx))
}

// EndTrial stops and removes a trial container, if there is one.
func (c Compose) EndTrial(ctx context.Context) error {
	out, err := c.docker(ctx, "ps", "--all", "--quiet", "--filter", "name=^/"+c.trial()+"$")
	if err != nil || len(out) == 0 {
		return err
	}
	if _, err := c.docker(ctx, "stop", "-t", "20", c.trial()); err != nil {
		return err
	}
	_, err = c.docker(ctx, "rm", "--force", c.trial())
	return err
}

// Start starts the server for everyone and waits until it answers as version,
// or as any version if that is empty.
func (c Compose) Start(ctx context.Context, version string) error {
	if _, err := c.compose(ctx, "up", "--detach", "--no-deps", service); err != nil {
		return err
	}
	id, err := c.container(ctx, service)
	if err != nil {
		return err
	}
	lost, err := c.lostNetwork(ctx, id)
	if err != nil {
		return err
	}
	if lost {
		if _, err := c.compose(ctx, "up", "--detach", "--no-deps", "--force-recreate", service); err != nil {
			return err
		}
		if id, err = c.container(ctx, service); err != nil {
			return err
		}
	}
	if err := c.allowRestarts(ctx, id); err != nil {
		return err
	}
	return c.ready(ctx, id, version, false)
}

// lostNetwork is lost_network in deploy/nas-update.sh: after a start that
// couldn't publish the port, Docker can bring the container up without a network.
func (c Compose) lostNetwork(ctx context.Context, id string) (bool, error) {
	var wanted int
	if err := c.inspect(ctx, "container", id, "{{len .HostConfig.PortBindings}}", &wanted); err != nil || wanted == 0 {
		return false, err
	}
	published, err := c.docker(ctx, "port", id)
	return len(published) == 0, err
}

// allowRestarts takes back what Stop did, because Compose doesn't notice it.
func (c Compose) allowRestarts(ctx context.Context, id string) error {
	now, err := c.settings(ctx, service)
	if err != nil {
		return err
	}
	_, err = c.docker(ctx, "update", "--restart", cmp.Or(now.Restart, "no"), id)
	return err
}

// Answers reports whether the server's container answers now.
func (c Compose) Answers(ctx context.Context) bool {
	id, err := c.container(ctx, service)
	if err != nil || id == "" {
		return false
	}
	_, err = c.version(ctx, id)
	return err == nil
}

// Serving returns the version of the running server. It leaves one that answers
// alone, unless only this machine can reach it, and starts it otherwise.
func (c Compose) Serving(ctx context.Context) (string, error) {
	id, err := c.container(ctx, service)
	if err != nil {
		return "", err
	}
	if id != "" {
		if version, err := c.version(ctx, id); err == nil {
			lost, err := c.lostNetwork(ctx, id)
			if err != nil {
				return "", err
			}
			if !lost {
				return version, c.allowRestarts(ctx, id)
			}
		}
	}
	if err := c.Start(ctx, ""); err != nil {
		return "", err
	}
	if id, err = c.container(ctx, service); err != nil {
		return "", err
	}
	return c.version(ctx, id)
}

// lastLine returns the end of a program's output, which says what went wrong.
func lastLine(out []byte) string {
	text := strings.TrimSpace(string(out))
	return text[strings.LastIndexByte(text, '\n')+1:]
}
