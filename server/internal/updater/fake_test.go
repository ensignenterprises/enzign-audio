package updater

import (
	"context"
	"errors"
	"slices"
	"strconv"
	"strings"
	"testing"
)

const imageName = Repository + ":beta"

// database is what matters about the server's database: which version wrote it
// last, and how often people used it.
type database struct {
	version string
	plays   int
}

// fakeHost models a machine: which image the name points to, which one the
// server's container has, what is in the database, and what is running.
type fakeHost struct {
	names     map[string]string // image name to ID
	versions  map[string]string // image ID to version
	container string            // image ID of the server's container
	restarts  bool              // whether Docker starts it after a reboot
	running   bool
	looping   bool // started, but it can't open the database yet
	starts    int
	db        database
	backups   map[string]database
	plays     int // that people made, wherever they ended up
	calls     []string

	failing map[string]error
	// confused is a call that fails once, after it took effect.
	confused string
	// away is how many calls from now on fail because Docker doesn't answer.
	away int
	// before and after hold what someone else does around the nth call.
	before, after map[int]func()
	// dead versions pass the trial but never answer as the real server.
	dead map[string]bool
	// broken versions fail the trial.
	broken map[string]bool
	// crash ends the updater's context at the nth call, before or after it
	// took effect.
	armed      bool // once an install begins
	crashAt    int
	crashAfter bool
	crash      context.CancelFunc
}

func newFakeHost() *fakeHost {
	return &fakeHost{
		names:     map[string]string{imageName: "id-1"},
		versions:  map[string]string{"id-1": "0.2.0-dev.1"},
		container: "id-1", restarts: true, running: true, starts: 1,
		db: database{version: "0.2.0-dev.1", plays: 1}, plays: 1,
		backups: map[string]database{}, failing: map[string]error{}, dead: map[string]bool{},
		broken: map[string]bool{}, before: map[int]func(){}, after: map[int]func(){},
	}
}

func (h *fakeHost) do(ctx context.Context, call string, effect func()) error {
	if ctx.Err() != nil {
		return ctx.Err()
	}
	h.calls = append(h.calls, call)
	n := len(h.calls)
	if someone := h.before[n]; h.armed && someone != nil {
		someone()
	}
	crashing := h.armed && h.crash != nil && len(h.calls) == h.crashAt
	if crashing && !h.crashAfter {
		h.crash()
		return ctx.Err()
	}
	if h.away > 0 {
		h.away--
		return errors.New("Docker is away")
	}
	if err := h.failing[call]; err != nil {
		return err
	}
	if effect != nil {
		effect()
	}
	if someone := h.after[n]; h.armed && someone != nil {
		someone()
	}
	if crashing {
		h.crash()
		return ctx.Err()
	}
	if h.armed && h.confused == call {
		h.confused = ""
		return errors.New("lost contact with Docker")
	}
	return nil
}

func (h *fakeHost) version() string { return h.versions[h.container] }

// launch runs the server's container for everyone, and people use it at once.
func (h *fakeHost) launch() error {
	h.starts++
	h.looping = true
	if newer(h.db.version, h.version()) {
		return errors.New("this version can't read a newer database")
	}
	h.db.version = h.version()
	if h.dead[h.version()] {
		return errors.New("the server does not answer")
	}
	h.running, h.looping = true, false
	h.plays++
	h.db.plays++
	return nil
}

// up is what docker compose up -d does, whoever runs it.
func (h *fakeHost) up() error {
	if h.running && h.container == h.names[imageName] {
		h.restarts = true
		return nil
	}
	h.container, h.restarts = h.names[imageName], true
	return h.launch()
}

// reboot restarts the machine. Docker starts the containers it may restart.
func (h *fakeHost) reboot() {
	h.running, h.looping = false, false
	if h.restarts {
		_ = h.launch()
	}
}

func (h *fakeHost) Image(ctx context.Context, _ string) (Image, error) {
	var image Image
	err := h.do(ctx, "image", func() { image = Image{ID: h.container, Name: imageName, Version: h.version()} })
	return image, err
}

func (h *fakeHost) Pull(ctx context.Context, ref string) (string, error) {
	_, digest, _ := strings.Cut(ref, "@")
	id := "id-" + digest
	return id, h.do(ctx, "pull", func() { h.versions[id] = digest })
}

func (h *fakeHost) Tag(ctx context.Context, id, name string) error {
	return h.do(ctx, "tag "+id, func() { h.names[name] = id })
}

func (h *fakeHost) Forget(ctx context.Context, id string) error {
	return h.do(ctx, "forget "+id, func() { delete(h.versions, id) })
}

func (h *fakeHost) Playable(context.Context) bool { return true }

func (h *fakeHost) LastStart(ctx context.Context) (string, error) {
	var started string
	err := h.do(ctx, "last start", func() { started = strconv.Itoa(h.starts) })
	return started, err
}

func (h *fakeHost) Stop(ctx context.Context) error {
	return h.do(ctx, "stop", func() { h.running, h.looping, h.restarts = false, false, false })
}

func (h *fakeHost) Backup(ctx context.Context, file string) error {
	var failed error
	err := h.do(ctx, "backup", func() {
		if h.running {
			failed = errors.New("someone started the server again")
			return
		}
		h.backups[file] = h.db
	})
	return errors.Join(err, failed)
}

func (h *fakeHost) Restore(ctx context.Context, file string) error {
	var failed error
	err := h.do(ctx, "restore", func() {
		backup, ok := h.backups[file]
		switch {
		case !ok || h.running:
			failed = errors.New("no such backup, or the server is running")
		case h.versions[h.names[imageName]] != backup.version:
			// The real command first tries the backup out with its own migrations.
			failed = errors.New("this version can't use the backup")
		default:
			h.db = backup
			if h.looping {
				_ = h.launch()
			}
		}
	})
	return errors.Join(err, failed)
}

func (h *fakeHost) Keep(ctx context.Context) error {
	return h.do(ctx, "keep", func() { h.names[imageName] = h.container })
}

func (h *fakeHost) PruneBackups(ctx context.Context) error { return h.do(ctx, "prune", nil) }

func (h *fakeHost) Trial(ctx context.Context, version string, _ bool) error {
	var failed error
	err := h.do(ctx, "trial", func() {
		if h.running {
			failed = errors.New("the database is in use")
			return
		}
		h.db.version = h.versions[h.names[imageName]]
		if h.db.version != version || h.broken[version] {
			failed = errors.New("the new version does not work") // but it changed the database
		}
	})
	return errors.Join(err, failed)
}

func (h *fakeHost) EndTrial(ctx context.Context) error { return h.do(ctx, "end trial", nil) }

func (h *fakeHost) Start(ctx context.Context, version string) error {
	var failed error
	err := h.do(ctx, "start", func() { failed = h.up() })
	if err == nil && failed == nil && version != "" && version != h.version() {
		return errors.New("wrong version")
	}
	return errors.Join(err, failed)
}

func (h *fakeHost) Answers(ctx context.Context) bool {
	var answers bool
	err := h.do(ctx, "answers", func() { answers = h.running })
	return err == nil && answers
}

func (h *fakeHost) Serving(ctx context.Context) (string, error) {
	if h.running {
		h.restarts = true
		return h.version(), h.do(ctx, "serving", nil)
	}
	err := h.Start(ctx, "")
	return h.version(), err
}

// check fails unless the server runs on its own database, with everything
// people did, and comes back after a reboot.
func (h *fakeHost) check(t *testing.T, version string) {
	t.Helper()
	if !h.running || h.version() != version || h.names[imageName] != h.container {
		t.Errorf("running %t with %s, and the name points to %s; want %s", h.running, h.version(), h.names[imageName], version)
	}
	if h.db.version != h.version() {
		t.Errorf("the server is %s but its database is from %s", h.version(), h.db.version)
	}
	if h.db.plays != h.plays {
		t.Errorf("the database has %d of the %d things people did", h.db.plays, h.plays)
	}
	if !h.restarts {
		t.Error("the server won't start after a reboot")
	}
	if t.Failed() {
		t.Fatalf("calls = %q", h.calls)
	}
}

// fakeReleases serves tags and vouches for them. A digest is the version.
type fakeReleases struct {
	tags     map[string]Release
	unsigned bool
	asked    []string
}

func (f *fakeReleases) publish(channel Channel, version string) {
	f.tags[string(channel)] = Release{Digest: version, Title: serverTitle, Version: version}
}

func (f *fakeReleases) Resolve(_ context.Context, tag string) (Release, error) {
	release, ok := f.tags[tag]
	if !ok {
		return Release{}, errors.New("no such tag")
	}
	return release, nil
}

func (f *fakeReleases) Verify(_ context.Context, ref, identity string) error {
	f.asked = append(f.asked, ref+" "+identity)
	if f.unsigned {
		return errNotVerified
	}
	return nil
}

func wantCalls(t *testing.T, host *fakeHost, want ...string) {
	t.Helper()
	if !slices.Equal(host.calls, want) {
		t.Fatalf("calls = %q\nwant    %q", host.calls, want)
	}
}
