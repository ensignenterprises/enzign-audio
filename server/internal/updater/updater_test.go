package updater

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

func start(t *testing.T, dir string, host *fakeHost, releases *fakeReleases) *Updater {
	t.Helper()
	u, err := New(Options{
		Host: host, Source: releases, Verifier: releases, StateDir: dir,
		ReplaceSelf: func(context.Context, string) error { return nil }, Log: slog.New(slog.DiscardHandler),
	})
	if err != nil {
		t.Fatal(err)
	}
	u.retry = time.Millisecond
	return u
}

func published(version string) *fakeReleases {
	f := &fakeReleases{tags: map[string]Release{}}
	f.publish(Beta, version)
	return f
}

func check(t *testing.T, u *Updater) updateipc.Status {
	t.Helper()
	if err := u.Check(t.Context()); err != nil {
		t.Fatal(err)
	}
	u.Wait()
	return u.Status(t.Context())
}

func update(ctx context.Context, t *testing.T, u *Updater, version string) {
	t.Helper()
	if got := check(t, u); got.State != updateipc.Available || got.Version != version {
		t.Fatalf("status = %+v, want %s on offer", got, version)
	}
	u.host.(*fakeHost).calls = nil
	if err := u.Install(ctx, version); err != nil {
		t.Fatal(err)
	}
	u.Wait()
}

func TestInstall(t *testing.T) {
	host, releases := newFakeHost(), published("0.2.0-dev.2")
	u := start(t, t.TempDir(), host, releases)
	update(t.Context(), t, u, "0.2.0-dev.2")
	wantCalls(t, host, "image", "pull", "stop", "backup", "tag id-0.2.0-dev.2", "trial", "start", "prune")
	got := u.Status(t.Context())
	if got.State != updateipc.Current || got.Last == nil || got.Last.Outcome != updateipc.Installed || host.running != "0.2.0-dev.2" {
		t.Fatalf("status = %+v, last = %+v, running %s", got, got.Last, host.running)
	}

	// The next update deletes the image before the previous one, no other.
	releases.publish(Beta, "0.2.0-dev.10")
	update(t.Context(), t, u, "0.2.0-dev.10")
	wantCalls(t, host, "image", "pull", "stop", "backup", "tag id-0.2.0-dev.10", "trial", "start", "forget id-1", "prune")
}

func TestFailedInstallPutsTheOldVersionBack(t *testing.T) {
	for _, tc := range []struct {
		name, failing string
		outcome       updateipc.Outcome
		calls         []string
	}{
		{"download", "pull", updateipc.Failed, []string{"image", "pull"}},
		{"backup", "backup", updateipc.RolledBack, []string{"image", "pull", "stop", "backup", "end trial", "start"}},
		{"trial", "trial", updateipc.RolledBack, []string{
			"image", "pull", "stop", "backup", "tag id-0.2.0-dev.2", "trial",
			"end trial", "stop", "tag id-1", "restore", "start",
		}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			host := newFakeHost()
			host.failing[tc.failing] = errors.New("no")
			u := start(t, t.TempDir(), host, published("0.2.0-dev.2"))
			update(t.Context(), t, u, "0.2.0-dev.2")
			wantCalls(t, host, tc.calls...)
			if last := u.Status(t.Context()).Last; last == nil || last.Outcome != tc.outcome {
				t.Fatalf("last = %+v, want %s", last, tc.outcome)
			}
			if host.running != "0.2.0-dev.1" || host.database != "0.2.0-dev.1" {
				t.Fatalf("running %q on a database of %q", host.running, host.database)
			}
		})
	}
}

// TestUpdaterDiesAnywhere ends the updater before and after each thing it does
// to the host. The next one must leave a server running on its own database.
func TestUpdaterDiesAnywhere(t *testing.T) {
	const steps = 8 // the calls in TestInstall
	for at := 1; at <= steps; at++ {
		for _, after := range []bool{false, true} {
			t.Run(fmt.Sprintf("call %d, after=%t", at, after), func(t *testing.T) {
				dir, host, releases := t.TempDir(), newFakeHost(), published("0.2.0-dev.2")
				ctx, cancel := context.WithCancel(t.Context())
				defer cancel()
				first := start(t, dir, host, releases)
				check(t, first)
				host.crashAt, host.crashAfter, host.crash = at, after, cancel
				update(ctx, t, first, "0.2.0-dev.2")
				if ctx.Err() == nil {
					t.Fatalf("did not reach call %d: %q", at, host.calls)
				}

				host.crash, host.calls = nil, nil
				next := start(t, dir, host, releases)
				next.Recover(t.Context())
				next.Wait()
				if host.running == "" || host.running != host.current() || host.database != host.running {
					t.Fatalf("running %q, image %q, database %q after %q", host.running, host.current(), host.database, host.calls)
				}
				if next.memory.Journal != nil {
					t.Fatalf("journal left behind: %+v", next.memory.Journal)
				}
			})
		}
	}
}

func TestUndoWaitsForTheHost(t *testing.T) {
	host := newFakeHost()
	host.failing["trial"] = errors.New("no")
	host.failing["start"] = errors.New("the LAN address is not up yet")
	u := start(t, t.TempDir(), host, published("0.2.0-dev.2"))
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	// Ends the updater after it tried to start the old version a few times.
	host.crashAt, host.crash = 20, cancel
	update(ctx, t, u, "0.2.0-dev.2")
	restores := 0
	for _, call := range host.calls {
		if call == "restore" {
			restores++
		}
	}
	if restores != 1 {
		t.Fatalf("restored the database %d times, want once: people may have used it since", restores)
	}
	if u.memory.Journal == nil {
		t.Fatal("forgot an update that is not undone yet")
	}
}

func TestOnlyTrustedReleasesAreOffered(t *testing.T) {
	host, releases, dir := newFakeHost(), published("0.2.0-dev.5"), t.TempDir()
	u := start(t, dir, host, releases)
	if got := check(t, u); got.State != updateipc.Available {
		t.Fatalf("status = %+v, want an offer", got)
	}
	if err := u.Install(t.Context(), "0.2.0-dev.4"); !errors.Is(err, errNotOffer) {
		t.Fatalf("installing something else: %v", err)
	}

	// A signed version that is newer than the running one, but older than one
	// this channel already had, even before a restart.
	releases.publish(Beta, "0.2.0-dev.3")
	u = start(t, dir, host, releases)
	if got := check(t, u); got.State != updateipc.Unknown || got.Problem != updateipc.NotVerified || got.Version != "" {
		t.Fatalf("status = %+v, want the replay refused", got)
	}

	releases.publish(Beta, "0.2.0-dev.6")
	releases.unsigned = true
	if got := check(t, u); got.Problem != updateipc.NotVerified {
		t.Fatalf("status = %+v, want the unsigned image refused", got)
	}
	releases.unsigned = false
	for _, wrong := range []Release{
		{Digest: "x", Title: updaterTitle, Version: "0.2.0-dev.6"},
		{Digest: "x", Title: serverTitle, Version: "latest"},
	} {
		releases.tags[string(Beta)] = wrong
		if got := check(t, u); got.Problem != updateipc.NotVerified {
			t.Fatalf("status = %+v, want %+v refused", got, wrong)
		}
	}
}

func TestHomeBuiltServerIsOfferedAnyRelease(t *testing.T) {
	host := newFakeHost()
	host.versions["id-1"] = ""
	if got := check(t, start(t, t.TempDir(), host, published("0.2.0-dev.1"))); got.State != updateipc.Available {
		t.Fatalf("status = %+v, want an offer", got)
	}
}

func TestStatusChecksOnlyWhenOld(t *testing.T) {
	releases := published("0.2.0-dev.1")
	u := start(t, t.TempDir(), newFakeHost(), releases)
	for range 3 {
		u.Status(t.Context())
		u.Wait()
	}
	if len(releases.asked) != 1 {
		t.Fatalf("checked %d times, want once", len(releases.asked))
	}
	u.now = func() time.Time { return time.Now().Add(checkEvery + time.Minute) }
	u.Status(t.Context())
	u.Wait()
	if len(releases.asked) != 2 {
		t.Fatalf("checked %d times after six hours, want twice", len(releases.asked))
	}
}

func TestChannelsAndSigners(t *testing.T) {
	const workflow = "https://github.com/ensignenterprises/enzign-audio/.github/workflows/server-release.yml@"
	for image, want := range map[string]string{
		Repository + ":beta":              workflow + "refs/heads/main",
		Repository + ":stable":            workflow + "refs/tags/v1.2.3",
		Repository + ":1.0.0":             "",
		"enzign-archive:local":            "",
		"example.com/enzign-archive:beta": "",
	} {
		channel, err := channelOf(image)
		if want == "" {
			if !errors.Is(err, errNotSetUp) {
				t.Errorf("%s follows %q", image, channel)
			}
			continue
		}
		if got := channel.identity("1.2.3"); err != nil || got != want {
			t.Errorf("%s trusts %s, want %s", image, got, want)
		}
	}
}
