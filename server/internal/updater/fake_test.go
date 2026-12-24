package updater

import (
	"context"
	"errors"
	"slices"
	"strings"
	"testing"
)

const imageName = Repository + ":beta"

// fakeHost models what matters on a machine: which image the name points to,
// which version last wrote the database, and what is running.
type fakeHost struct {
	names    map[string]string // image name to ID
	versions map[string]string // image ID to version
	database string            // version that wrote it
	backups  map[string]string
	running  string // version, or "" when stopped
	calls    []string

	failing map[string]error
	// crash ends the updater's context at the nth call, before or after it
	// took effect.
	crashAt    int
	crashAfter bool
	crash      context.CancelFunc
}

func newFakeHost() *fakeHost {
	return &fakeHost{
		names:    map[string]string{imageName: "id-1"},
		versions: map[string]string{"id-1": "0.2.0-dev.1"},
		database: "0.2.0-dev.1", running: "0.2.0-dev.1",
		backups: map[string]string{}, failing: map[string]error{},
	}
}

func (h *fakeHost) do(ctx context.Context, call string, effect func()) error {
	if ctx.Err() != nil {
		return ctx.Err()
	}
	h.calls = append(h.calls, call)
	crashing := h.crash != nil && len(h.calls) == h.crashAt
	if crashing && !h.crashAfter {
		h.crash()
		return ctx.Err()
	}
	if err := h.failing[call]; err != nil {
		return err
	}
	if effect != nil {
		effect()
	}
	if crashing {
		h.crash()
		return ctx.Err()
	}
	return nil
}

func (h *fakeHost) current() string { return h.versions[h.names[imageName]] }

func (h *fakeHost) Image(ctx context.Context, _ string) (Image, error) {
	id := h.names[imageName]
	return Image{ID: id, Name: imageName, Version: h.versions[id]}, h.do(ctx, "image", nil)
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

func (h *fakeHost) Stop(ctx context.Context) error {
	return h.do(ctx, "stop", func() { h.running = "" })
}

func (h *fakeHost) Backup(ctx context.Context, file string) error {
	if h.running != "" {
		return errors.New("backed up while people could still change things")
	}
	return h.do(ctx, "backup", func() { h.backups[file] = h.database })
}

func (h *fakeHost) Restore(ctx context.Context, file string) error {
	if _, ok := h.backups[file]; !ok {
		return errors.New("no such backup")
	}
	return h.do(ctx, "restore", func() { h.database = h.backups[file] })
}

func (h *fakeHost) PruneBackups(ctx context.Context) error { return h.do(ctx, "prune", nil) }

func (h *fakeHost) Trial(ctx context.Context, version string, _ bool) error {
	// A new version changes the database even if it then fails.
	h.database = h.current()
	if h.current() != version {
		return errors.New("wrong version")
	}
	return h.do(ctx, "trial", nil)
}

func (h *fakeHost) EndTrial(ctx context.Context) error { return h.do(ctx, "end trial", nil) }

func (h *fakeHost) Start(ctx context.Context, version string) error {
	if newer(h.database, h.current()) {
		return errors.New("this version can't read a newer database")
	}
	if version != "" && version != h.current() {
		return errors.New("wrong version")
	}
	return h.do(ctx, "start", func() { h.running, h.database = h.current(), h.current() })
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
