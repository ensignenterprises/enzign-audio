package updater

import (
	"context"
	"errors"
	"log/slog"
	"path/filepath"
	"sync"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

// checkEvery is how old a check may get before asking for the status starts
// another. Nothing is checked while nobody asks (ADR 0009).
const checkEvery = 6 * time.Hour

var (
	errBusy     = errors.New("updater: already checking or installing")
	errNotOffer = errors.New("updater: this version is not on offer")
)

// Options are what an Updater works with.
type Options struct {
	Host     Host
	Source   Source
	Verifier Verifier
	// StateDir keeps what must survive a restart.
	StateDir string
	// ReplaceSelf moves the updater itself to a version, after the server. It
	// reports whether this process is about to be replaced.
	ReplaceSelf func(ctx context.Context, version string) (bool, error)
	Log         *slog.Logger
}

// Updater checks for releases and installs them, one thing at a time.
type Updater struct {
	host     Host
	source   Source
	verifier Verifier
	self     func(context.Context, string) (bool, error)
	log      *slog.Logger
	store    store
	now      func() time.Time
	retry    time.Duration
	linger   time.Duration
	jobs     sync.WaitGroup

	mu     sync.Mutex
	memory memory
	status updateipc.Status
	offer  Release
	// replacing is set while another container takes this one's place.
	replacing bool
}

// New returns an Updater that remembers what earlier ones did. Call Recover
// before serving requests.
func New(o Options) (*Updater, error) {
	u := &Updater{
		host: o.Host, source: o.Source, verifier: o.Verifier, self: o.ReplaceSelf, log: o.Log,
		store: store{filepath.Join(o.StateDir, "updater.json")}, now: time.Now, retry: 30 * time.Second, linger: 30 * time.Second,
	}
	var err error
	if u.memory, err = u.store.load(); err != nil {
		return nil, err
	}
	if u.memory.Trusted == nil {
		u.memory.Trusted = map[Channel]string{}
	}
	u.status = updateipc.Status{State: updateipc.Unknown, Last: u.memory.Last}
	return u, nil
}

// Wait returns once running jobs have ended. Cancel their context first.
func (u *Updater) Wait() { u.jobs.Wait() }

// Status reports what the updater knows, and starts a check if that is old.
func (u *Updater) Status(ctx context.Context) updateipc.Status {
	u.mu.Lock()
	stale := u.now().Sub(u.status.CheckedAt) > checkEvery
	u.mu.Unlock()
	if stale {
		_ = u.Check(ctx) // or it is busy, which the status says
	}
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.status
}

// Check starts looking for a new version. The job runs until ctx ends.
func (u *Updater) Check(ctx context.Context) error {
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.busy() {
		return errBusy
	}
	u.status.State, u.status.Problem = updateipc.Checking, ""
	u.jobs.Go(func() { u.check(ctx) })
	return nil
}

// Install starts installing version, which must be the one on offer.
func (u *Updater) Install(ctx context.Context, version string) error {
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.busy() {
		return errBusy
	}
	if u.status.State != updateipc.Available || u.offer.Version != version {
		return errNotOffer
	}
	offer := u.offer
	u.status.State, u.status.Step = updateipc.Installing, updateipc.Downloading
	u.jobs.Go(func() { u.run(ctx, offer) })
	return nil
}

func (u *Updater) busy() bool {
	return u.replacing || u.status.State == updateipc.Checking || u.status.State == updateipc.Installing
}

func (u *Updater) check(ctx context.Context) {
	running, channel, release, err := u.look(ctx)
	u.mu.Lock()
	defer u.mu.Unlock()
	if err == nil {
		err = u.trust(channel, release)
	}
	u.offer = Release{}
	u.status.CheckedAt, u.status.Channel, u.status.Version = u.now(), string(channel), ""
	switch {
	case errors.Is(err, errNotSetUp):
		u.status.State, u.status.Problem = updateipc.Unknown, updateipc.NotSetUp
	case errors.Is(err, errNotVerified):
		u.log.Error("refused a release", "error", err)
		u.status.State, u.status.Problem = updateipc.Unknown, updateipc.NotVerified
	case err != nil:
		u.log.Warn("could not check for updates", "error", err)
		u.status.State, u.status.Problem = updateipc.Unknown, updateipc.Unreachable
	case newer(release.Version, running.Version):
		u.offer = release
		u.status.State, u.status.Version = updateipc.Available, release.Version
	default:
		u.status.State = updateipc.Current
	}
}

// look finds the running server, the channel it follows and the release there.
func (u *Updater) look(ctx context.Context) (Image, Channel, Release, error) {
	running, err := u.host.Image(ctx, service)
	if err != nil {
		return Image{}, "", Release{}, err
	}
	channel, err := channelOf(running.Name)
	if err != nil {
		return running, "", Release{}, err
	}
	release, err := find(ctx, u.source, u.verifier, channel, string(channel), serverTitle)
	return running, channel, release, err
}

// trust refuses a release older than one this channel already had, so nobody
// can bring back a version with a known hole.
func (u *Updater) trust(channel Channel, release Release) error {
	if newest := u.memory.Trusted[channel]; newest != "" && newer(newest, release.Version) {
		return errors.Join(errNotVerified, errors.New("the channel went back to an older version"))
	}
	if u.memory.Trusted[channel] == release.Version {
		return nil
	}
	u.memory.Trusted[channel] = release.Version
	return u.store.save(u.memory)
}

func (u *Updater) run(ctx context.Context, release Release) {
	u.log.Info("installing", "version", release.Version, "digest", release.Digest)
	outcome, err := u.install(ctx, release)
	switch {
	case errors.Is(err, errNotOffer):
		u.log.Info("the server is already newer than the offer", "version", release.Version)
		u.mu.Lock()
		u.offer = Release{}
		u.status = updateipc.Status{State: updateipc.Unknown, Channel: u.status.Channel, Last: u.memory.Last}
		u.mu.Unlock()
		return
	case outcome == "":
		u.log.Warn("stopping during an update; the next start finishes with it", "error", err)
		return
	case err != nil:
		u.log.Error("the update did not start", "version", release.Version, "error", err)
	}
	u.log.Info("finished", "version", release.Version, "outcome", outcome)
	u.finish(release.Version, outcome)
	if outcome == updateipc.Installed {
		u.replaceSelf(ctx, release.Version)
	}
}

// replaceSelf moves the updater to the server's new version. It first gives the
// apps time to hear how the update went, because nobody answers meanwhile.
func (u *Updater) replaceSelf(ctx context.Context, version string) {
	select {
	case <-ctx.Done():
		return
	case <-time.After(u.linger):
	}
	u.mu.Lock()
	if u.busy() {
		u.mu.Unlock()
		return // the next update does it
	}
	u.replacing = true
	u.mu.Unlock()
	started, err := u.self(ctx, version)
	if err != nil {
		u.log.Warn("the updater itself stays on its version", "error", err)
	}
	if started { // This process ends any moment, unless that fails.
		select {
		case <-ctx.Done():
		case <-time.After(5 * time.Minute):
		}
	}
	u.mu.Lock()
	u.replacing = false
	u.mu.Unlock()
}

func (u *Updater) setStep(step updateipc.Step) {
	u.mu.Lock()
	defer u.mu.Unlock()
	u.status.Step = step
}

// finish reports how an install ended. The next status starts a new check.
func (u *Updater) finish(version string, outcome updateipc.Outcome) {
	u.mu.Lock()
	defer u.mu.Unlock()
	last := &updateipc.Result{Version: version, Outcome: outcome, FinishedAt: u.now().UTC()}
	u.memory.Last = last
	if err := u.store.save(u.memory); err != nil {
		u.log.Warn("could not record the update", "error", err)
	}
	u.offer = Release{}
	u.status = updateipc.Status{State: updateipc.Unknown, Channel: u.status.Channel, Last: last}
	if outcome == updateipc.Installed {
		u.status.State, u.status.CheckedAt = updateipc.Current, u.now()
	}
}
