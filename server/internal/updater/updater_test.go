package updater

import (
	"context"
	"errors"
	"log/slog"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

func start(t *testing.T, dir string, host *fakeHost, releases *fakeReleases) *Updater {
	t.Helper()
	u, err := New(Options{
		Host: host, Source: releases, Verifier: releases, StateDir: dir,
		ReplaceSelf: func(context.Context, string) (bool, error) { return false, nil }, Log: slog.New(slog.DiscardHandler),
	})
	if err != nil {
		t.Fatal(err)
	}
	u.retry, u.linger = time.Millisecond, 0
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
	host := u.host.(*fakeHost)
	host.calls, host.armed = nil, true
	if err := u.Install(ctx, version); err != nil {
		t.Fatal(err)
	}
	u.Wait()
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
