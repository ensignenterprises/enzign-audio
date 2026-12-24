package updater

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

const (
	was  = "0.2.0-dev.1"
	next = "0.2.0-dev.2"
)

func wantLast(t *testing.T, u *Updater, want updateipc.Outcome) {
	t.Helper()
	if last := u.memory.Last; last == nil || last.Outcome != want {
		t.Fatalf("last = %+v, want %s", last, want)
	}
}

func TestInstall(t *testing.T) {
	host, releases := newFakeHost(), published(next)
	u := start(t, t.TempDir(), host, releases)
	update(t.Context(), t, u, next)
	wantCalls(t, host, "image", "pull", "stop", "backup", "tag id-"+next, "trial", "start", "prune")
	host.check(t, next)
	wantLast(t, u, updateipc.Installed)
	if got := u.Status(t.Context()); got.State != updateipc.Current {
		t.Fatalf("status = %+v", got)
	}

	// The next update deletes the image before the previous one, no other.
	releases.publish(Beta, "0.2.0-dev.10")
	update(t.Context(), t, u, "0.2.0-dev.10")
	wantCalls(t, host, "image", "pull", "stop", "backup", "tag id-0.2.0-dev.10", "trial", "start", "forget id-1", "prune")
	host.check(t, "0.2.0-dev.10")
}

func TestFailedInstallPutsTheOldVersionBack(t *testing.T) {
	undone := []string{"end trial", "stop", "restore", "tag id-1", "start", "prune"}
	for _, tc := range []struct {
		name    string
		prepare func(*fakeHost)
		outcome updateipc.Outcome
		calls   []string
	}{
		{"download", func(h *fakeHost) { h.failing["pull"] = errors.New("no") }, updateipc.Failed, []string{"image", "pull"}},
		{"backup", func(h *fakeHost) { h.failing["backup"] = errors.New("no") }, updateipc.RolledBack, []string{
			"image", "pull", "stop", "backup", "end trial", "tag id-1", "start", "prune",
		}},
		{"trial", func(h *fakeHost) { h.failing["trial"] = errors.New("no") }, updateipc.RolledBack, append([]string{
			"image", "pull", "stop", "backup", "tag id-" + next, "trial",
		}, undone...)},
		{"real start", func(h *fakeHost) { h.dead[next] = true }, updateipc.RolledBack, append([]string{
			"image", "pull", "stop", "backup", "tag id-" + next, "trial", "start", "stop",
		}, undone...)},
	} {
		t.Run(tc.name, func(t *testing.T) {
			host := newFakeHost()
			tc.prepare(host)
			u := start(t, t.TempDir(), host, published(next))
			update(t.Context(), t, u, next)
			wantCalls(t, host, tc.calls...)
			wantLast(t, u, tc.outcome)
			host.check(t, was)
		})
	}
}

// TestUpdaterDiesAnywhere ends the updater before and after each thing it does
// to the host, and lets the machine go on in different ways. The next updater
// must leave a server running on its own database, with nothing lost.
func TestUpdaterDiesAnywhere(t *testing.T) {
	const steps = 8 // the calls in TestInstall
	for name, meanwhile := range map[string]func(*fakeHost){
		"at once":                   func(*fakeHost) {},
		"after a reboot":            func(h *fakeHost) { h.reboot() },
		"after the boot job":        func(h *fakeHost) { h.reboot(); _ = h.up() },
		"after a repair by hand":    func(h *fakeHost) { _ = h.up(); h.plays += 50; h.db.plays += 50 },
		"after a newer one by hand": func(h *fakeHost) { h.versions["id-9"], h.names[imageName] = "0.2.0-dev.9", "id-9"; _ = h.up() },
	} {
		for at := 1; at <= steps; at++ {
			for _, after := range []bool{false, true} {
				t.Run(fmt.Sprintf("%s, call %d, after=%t", name, at, after), func(t *testing.T) {
					dir, host, releases := t.TempDir(), newFakeHost(), published(next)
					ctx, cancel := context.WithCancel(t.Context())
					defer cancel()
					first := start(t, dir, host, releases)
					check(t, first)
					host.crashAt, host.crashAfter, host.crash = at, after, cancel
					update(ctx, t, first, next)
					if ctx.Err() == nil {
						t.Fatalf("did not reach call %d: %q", at, host.calls)
					}

					host.crash, host.calls = nil, nil
					meanwhile(host)
					second := start(t, dir, host, releases)
					second.Recover(t.Context())
					second.Wait()
					host.check(t, host.version())
					if second.memory.Journal != nil {
						t.Fatalf("journal left behind: %+v", second.memory.Journal)
					}
				})
			}
		}
	}
}

func TestKeepsAUsedDatabaseEvenIfTheServerIsDown(t *testing.T) {
	dir, host := t.TempDir(), newFakeHost()
	ctx, cancel := context.WithCancel(t.Context())
	first := start(t, dir, host, published(next))
	check(t, first)
	host.crashAt, host.crash = 6, cancel // before the trial
	update(ctx, t, first, next)

	// Someone starts the server by hand, uses it, and later it breaks.
	host.crash = nil
	if err := host.up(); err != nil {
		t.Fatal(err)
	}
	host.running = false
	host.failing["start"] = errors.New("the library's disk is missing")
	host.calls = nil
	ctx, cancel = context.WithCancel(t.Context())
	host.crashAt, host.crash = 10, cancel
	second := start(t, dir, host, published(next))
	second.Recover(ctx)
	second.Wait()
	for _, call := range host.calls {
		if call == "restore" || call == "stop" {
			t.Fatalf("replaced a database that people used: %q", host.calls)
		}
	}
	if host.db.plays != host.plays || second.memory.Journal == nil {
		t.Fatalf("%d of %d plays, journal %+v", host.db.plays, host.plays, second.memory.Journal)
	}
}

func TestUndoWaitsForTheHost(t *testing.T) {
	host := newFakeHost()
	host.failing["trial"] = errors.New("no")
	host.failing["start"] = errors.New("the LAN address is not up yet")
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	u := start(t, t.TempDir(), host, published(next))
	// Ends the updater after it tried to start the old version a few times.
	host.crashAt, host.crash = 20, cancel
	update(ctx, t, u, next)
	restores := 0
	for _, call := range host.calls {
		if call == "restore" {
			restores++
		}
	}
	if restores != 1 {
		t.Fatalf("restored the database %d times, want once", restores)
	}
	if u.memory.Journal == nil {
		t.Fatal("forgot an update that is not undone yet")
	}
}

// A full disk can keep the updater from writing down that it restored the
// database. It must not let anyone use the server before it has.
func TestNobodyUsesARestoredDatabaseBeforeThatIsWrittenDown(t *testing.T) {
	dir, host := t.TempDir(), newFakeHost()
	host.failing["trial"] = errors.New("no")
	u := start(t, dir, host, published(next))
	check(t, u)
	entry := journal{Phase: switching, Version: next, Old: Image{ID: "id-1", Name: imageName, Version: was}, LastStart: "1", Backup: "b"}
	host.backups["b"] = host.db
	host.running = false
	if err := u.record(&entry); err != nil {
		t.Fatal(err)
	}
	if err := os.Chmod(dir, 0o500); err != nil { //nolint:gosec // the test needs a folder it can't write to
		t.Fatal(err)
	}
	if os.Geteuid() == 0 {
		t.Skip("root can write anywhere")
	}
	if _, err := u.trySettle(t.Context(), &entry); !errors.Is(err, fs.ErrPermission) {
		t.Fatalf("settling without a disk to write to: %v", err)
	}
	if host.running || entry.Phase != switching {
		t.Fatalf("running %t in phase %s", host.running, entry.Phase)
	}
	if err := os.Chmod(dir, 0o700); err != nil { //nolint:gosec // undone above
		t.Fatal(err)
	}
	if outcome, err := u.trySettle(t.Context(), &entry); err != nil || outcome != updateipc.RolledBack {
		t.Fatalf("settled as %q, %v", outcome, err)
	}
	host.check(t, was)
}

func TestAnOldOfferNeverDowngradesTheServer(t *testing.T) {
	host := newFakeHost()
	u := start(t, t.TempDir(), host, published(next))
	check(t, u)
	host.versions["id-9"], host.names[imageName] = "0.2.0-dev.9", "id-9"
	if err := host.up(); err != nil {
		t.Fatal(err)
	}
	host.calls = nil
	if err := u.Install(t.Context(), next); err != nil {
		t.Fatal(err)
	}
	u.Wait()
	wantCalls(t, host, "image")
	host.check(t, "0.2.0-dev.9")
	if u.status.State != updateipc.Unknown || u.memory.Last != nil {
		t.Fatalf("status = %+v", u.status)
	}
}

// Someone downloaded another version without starting it. "Rolled back" must
// mean the version that ran before.
func TestUndoIgnoresAnImageThatNeverRan(t *testing.T) {
	host := newFakeHost()
	host.versions["id-8"], host.names[imageName] = "0.2.0-dev.8", "id-8"
	host.failing["backup"] = errors.New("no")
	u := start(t, t.TempDir(), host, published("0.2.0-dev.9"))
	update(t.Context(), t, u, "0.2.0-dev.9")
	wantLast(t, u, updateipc.RolledBack)
	host.check(t, was)
}
