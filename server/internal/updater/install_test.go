package updater

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"slices"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

const (
	was  = "0.2.0-dev.1"
	next = "0.2.0-dev.2"
)

// Where these come in the calls of TestInstall.
const (
	callStop  = 5
	callTrial = 11
	callStart = 12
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
	wantCalls(t, host, "image", "pull", "last start", "image", "stop", "last start", "image", "tag id-1", "backup",
		"tag id-"+next, "trial", "start", "prune")
	host.check(t, next)
	wantLast(t, u, updateipc.Installed)
	if got := u.Status(t.Context()); got.State != updateipc.Current {
		t.Fatalf("status = %+v", got)
	}

	// The next update deletes the image before the previous one, no other.
	releases.publish(Beta, "0.2.0-dev.10")
	update(t.Context(), t, u, "0.2.0-dev.10")
	wantCalls(t, host, "image", "pull", "last start", "image", "stop", "last start", "image", "tag id-"+next, "backup",
		"tag id-0.2.0-dev.10", "trial", "start", "forget id-1", "prune")
	host.check(t, "0.2.0-dev.10")
}

func TestFailedInstallPutsTheOldVersionBack(t *testing.T) {
	began := []string{"image", "pull", "last start", "image", "stop", "last start", "image", "tag id-1", "backup"}
	undone := []string{"last start", "stop", "last start", "tag id-1", "last start", "restore", "start", "prune"}
	for _, tc := range []struct {
		name    string
		prepare func(*fakeHost)
		outcome updateipc.Outcome
		calls   []string
	}{
		{"download", func(h *fakeHost) { h.failing["pull"] = errors.New("no") }, updateipc.Failed, []string{"image", "pull"}},
		{"backup", func(h *fakeHost) { h.failing["backup"] = errors.New("no") }, updateipc.RolledBack,
			slices.Concat(began, []string{"end trial", "last start", "tag id-1", "last start", "start", "prune"})},
		{"trial", func(h *fakeHost) { h.broken[next] = true }, updateipc.RolledBack,
			slices.Concat(began, []string{"tag id-" + next, "trial", "end trial"}, undone)},
		{"real start", func(h *fakeHost) { h.dead[next] = true }, updateipc.RolledBack,
			slices.Concat(began, []string{"tag id-" + next, "trial", "start", "end trial", "answers", "stop", "last start", "image"}, undone)},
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
	const steps = 13 // the calls in TestInstall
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
	host.crashAt, host.crash = callTrial, cancel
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
	host.broken[next] = true
	host.failing["start"] = errors.New("the LAN address is not up yet")
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	u := start(t, t.TempDir(), host, published(next))
	// Ends the updater after it tried to start the old version a few times.
	host.crashAt, host.crash = 30, cancel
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
	host.broken[next] = true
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

// TestSomeoneElseActsAnywhere lets a person or the boot job do something before
// and after each step of an update. Whatever they do, the server must end up
// running on its own database, with everything people did.
func TestSomeoneElseActsAnywhere(t *testing.T) {
	const most = 28 // more calls than any of these updates makes
	for name, act := range map[string]func(*fakeHost){
		"compose up": func(h *fakeHost) { _ = h.up() },
		"a newer version by hand": func(h *fakeHost) {
			h.versions["id-9"], h.names[imageName] = "0.2.0-dev.9", "id-9"
			_ = h.up()
		},
		"the server crashes": func(h *fakeHost) {
			if h.running && h.restarts {
				h.running = false
				_ = h.launch()
			}
		},
		"Docker is away": func(h *fakeHost) { h.away = 2 },
	} {
		for how, prepare := range map[string]func(*fakeHost){
			"works":             func(*fakeHost) {},
			"fails trial":       func(h *fakeHost) { h.broken[next] = true },
			"fails backup":      func(h *fakeHost) { h.failing["backup"] = errors.New("no") },
			"fails real start":  func(h *fakeHost) { h.dead[next] = true },
			"fails once it ran": func(h *fakeHost) { h.confused = "start" },
		} {
			for at := 1; at <= most; at++ {
				for _, after := range []bool{false, true} {
					t.Run(fmt.Sprintf("%s, %s, call %d, after=%t", name, how, at, after), func(t *testing.T) {
						t.Parallel()
						host := newFakeHost()
						prepare(host)
						u := start(t, t.TempDir(), host, published(next))
						check(t, u)
						host.calls, host.armed = nil, true
						once := func() {
							host.before[at], host.after[at] = nil, nil
							act(host)
						}
						if after {
							host.after[at] = once
						} else {
							host.before[at] = once
						}
						ctx, cancel := context.WithCancel(t.Context())
						defer cancel()
						// Only an update that is stuck makes this many calls.
						host.before[400] = cancel
						if err := u.Install(ctx, next); err != nil {
							t.Fatal(err)
						}
						u.Wait()
						if host.db.plays != host.plays {
							t.Errorf("the database has %d of the %d things people did", host.db.plays, host.plays)
						}
						if ctx.Err() != nil && host.dead[host.version()] && host.starts > 2 {
							return // Someone else started a version that doesn't work. The updater can't know that nobody used it.
						}
						host.check(t, host.version())
						if name == "a newer version by hand" && host.versions["id-9"] != "" && host.version() != "0.2.0-dev.9" {
							t.Fatalf("their version was replaced by %s: %q", host.version(), host.calls)
						}
					})
				}
			}
		}
	}
}

// After a reboot, the updater and the boot job start at the same time.
func TestBootJobActsDuringRecovery(t *testing.T) {
	for cut := callStop; cut <= callStart; cut++ {
		for at := 1; at <= 12; at++ {
			for _, after := range []bool{false, true} {
				t.Run(fmt.Sprintf("cut off after call %d, boot job at %d, after=%t", cut, at, after), func(t *testing.T) {
					t.Parallel()
					dir, host := t.TempDir(), newFakeHost()
					ctx, cancel := context.WithCancel(t.Context())
					defer cancel()
					first := start(t, dir, host, published(next))
					host.crashAt, host.crashAfter, host.crash = cut, true, cancel
					update(ctx, t, first, next)
					host.crash, host.calls = nil, nil
					host.reboot()
					boot := func() { _ = host.up() }
					if after {
						host.after[at] = boot
					} else {
						host.before[at] = boot
					}
					limited, stop := context.WithCancel(t.Context())
					defer stop()
					host.before[400] = stop
					second := start(t, dir, host, published(next))
					second.Recover(limited)
					second.Wait()
					host.check(t, host.version())
				})
			}
		}
	}
}

func TestAFailedStartIsUndoneOnceThatCanBeWrittenDown(t *testing.T) {
	if os.Geteuid() == 0 {
		t.Skip("root can write anywhere")
	}
	dir, host := t.TempDir(), newFakeHost()
	host.dead[next] = true
	u := start(t, dir, host, published(next))
	// From the failed start until after the first try to write it down.
	host.before[callStart] = func() { _ = os.Chmod(dir, 0o500) }
	host.before[callStart+6] = func() { _ = os.Chmod(dir, 0o700) }
	host.before[400] = func() { t.Error("stuck") }
	update(t.Context(), t, u, next)
	_ = os.Chmod(dir, 0o700)
	wantLast(t, u, updateipc.RolledBack)
	host.check(t, was)
}

func TestAVersionThatPeopleUseIsKeptWhenItsStartLooksFailed(t *testing.T) {
	host := newFakeHost()
	host.confused = "start"
	u := start(t, t.TempDir(), host, published(next))
	update(t.Context(), t, u, next)
	wantLast(t, u, updateipc.Installed)
	host.check(t, next)
}
