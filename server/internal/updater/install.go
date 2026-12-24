package updater

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

// backupPrefix starts the names of the backups made before updates, as paths
// inside the server's container.
const backupPrefix = "/data/backups/before-update-"

// Host is what an install does to the machine. Compose implements it.
type Host interface {
	Image(ctx context.Context, service string) (Image, error)
	Pull(ctx context.Context, ref string) (id string, err error)
	Tag(ctx context.Context, id, name string) error
	Forget(ctx context.Context, id string) error
	Playable(ctx context.Context) bool
	// LastStart identifies the server's container and when it last started.
	LastStart(ctx context.Context) (string, error)
	// Keep points the server's image name at the image its container has, so
	// that docker compose up doesn't replace it.
	Keep(ctx context.Context) error
	Stop(ctx context.Context) error
	Backup(ctx context.Context, file string) error
	Restore(ctx context.Context, file string) error
	PruneBackups(ctx context.Context) error
	Trial(ctx context.Context, version string, playable bool) error
	EndTrial(ctx context.Context) error
	Start(ctx context.Context, version string) error
	// Answers reports whether the server's container answers now.
	Answers(ctx context.Context) bool
	// Serving returns the version of the running server. It starts the server
	// if it isn't answering.
	Serving(ctx context.Context) (string, error)
}

// install replaces the running server with release and says how that ended. An
// error without an outcome means ctx ended, because the updater is stopping,
// or that release isn't newer. The next updater deals with a cut-off install.
func (u *Updater) install(ctx context.Context, release Release) (updateipc.Outcome, error) {
	if _, err := u.replaceable(ctx, release); err != nil {
		return outcomeOf(err), err
	}
	id, err := u.host.Pull(ctx, release.Ref())
	if err != nil {
		return updateipc.Failed, err
	}
	playable := u.host.Playable(ctx)
	// The download may have taken long, so look again at what is running. A
	// start after this one is someone else's.
	started, err := u.host.LastStart(ctx)
	if err != nil {
		return updateipc.Failed, err
	}
	old, err := u.replaceable(ctx, release)
	if err != nil {
		return outcomeOf(err), err
	}
	u.log.Info("switching", "version", release.Version, "checks_audio", playable)
	entry := journal{
		Phase: stopping, Version: release.Version, Old: old, LastStart: started,
		Backup: backupPrefix + u.now().UTC().Format("20060102-150405") + ".db",
	}
	if err := u.record(&entry); err != nil {
		return updateipc.Failed, err
	}
	if err := u.change(ctx, &entry, id, playable); err != nil {
		if ctx.Err() != nil {
			return "", err
		}
		u.log.Error("the update failed", "version", release.Version, "error", err)
		u.setStep(updateipc.RollingBack)
		return u.settle(ctx, &entry)
	}
	u.tidy(ctx, old.ID)
	return updateipc.Installed, nil
}

// replaceable returns the server's image, or errNotOffer if release isn't newer.
// Someone may have updated the server by hand since the check.
func (u *Updater) replaceable(ctx context.Context, release Release) (Image, error) {
	old, err := u.host.Image(ctx, service)
	if err == nil && !newer(release.Version, old.Version) {
		err = errNotOffer
	}
	return old, err
}

// outcomeOf is Failed, unless there was nothing to do.
func outcomeOf(err error) updateipc.Outcome {
	if errors.Is(err, errNotOffer) {
		return ""
	}
	return updateipc.Failed
}

// change does the steps of an install that can be undone.
func (u *Updater) change(ctx context.Context, entry *journal, id string, playable bool) error {
	u.setStep(updateipc.BackingUp)
	if err := u.host.Stop(ctx); err != nil {
		return err
	}
	// Whatever people did until now will be in the backup, even if the server
	// restarted by itself since the last look. But it must be the same server.
	started, err := u.host.LastStart(ctx)
	if err != nil {
		return err
	}
	if now, err := u.host.Image(ctx, service); err != nil || now.ID != entry.Old.ID {
		return errors.Join(errors.New("the server was replaced meanwhile"), err)
	}
	// The name may point to something newer that was only downloaded.
	if err := u.host.Tag(ctx, entry.Old.ID, entry.Old.Name); err != nil {
		return err
	}
	if err := u.host.Backup(ctx, entry.Backup); err != nil {
		return fmt.Errorf("back up the database: %w", err)
	}
	if err := u.advance(entry, switching, started); err != nil {
		return err
	}
	u.setStep(updateipc.Testing)
	if err := u.host.Tag(ctx, id, entry.Old.Name); err != nil {
		return err
	}
	if err := u.host.Trial(ctx, entry.Version, playable); err != nil {
		return fmt.Errorf("try the new version: %w", err)
	}
	u.setStep(updateipc.Restarting)
	if err := u.host.Start(ctx, entry.Version); err != nil {
		entry.failedStart = true
		return fmt.Errorf("start the new version: %w", err)
	}
	// People can use the new version now, so nothing may undo it any more. If
	// this can't be written down, the next updater sees that the server started.
	if err := u.advance(entry, done, entry.LastStart); err != nil {
		u.log.Warn("could not record the update", "error", err)
	}
	return nil
}

// disown stops a new version that this process started for everyone but that
// doesn't work, and notes that the start was the updater's own. It is repeated
// until that is written down. Should the updater end before, the next one can't
// know whose start it was, and keeps the server.
func (u *Updater) disown(ctx context.Context, entry *journal) error {
	if !entry.disowned {
		// Starting it can also fail after people could use it. Then it stays.
		if u.host.Answers(ctx) {
			entry.failedStart = false
			return nil
		}
		if err := u.host.Stop(ctx); err != nil {
			return err
		}
		started, err := u.host.LastStart(ctx)
		if err != nil {
			return err
		}
		// Someone may have put another version there until just now.
		now, err := u.host.Image(ctx, service)
		if err != nil && !errors.Is(err, errNoContainer) {
			return err
		}
		if err == nil && now.Version != entry.Version {
			entry.failedStart = false
			return nil
		}
		entry.disowned, entry.ownStart = true, started
	}
	if err := u.advance(entry, entry.Phase, entry.ownStart); err != nil {
		return err
	}
	entry.failedStart = false
	return nil
}

// settle ends an install that failed or was cut off. It retries until the
// server answers or ctx ends, because after a reboot the disks or the network
// may not be there yet.
func (u *Updater) settle(ctx context.Context, entry *journal) (updateipc.Outcome, error) {
	for {
		outcome, err := u.trySettle(ctx, entry)
		if err == nil {
			return outcome, nil
		}
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
		u.log.Warn("the server is not back yet; trying again", "error", err,
			"backup", entry.Backup, "previous_image", entry.Old.ID)
		select {
		case <-ctx.Done():
			return "", ctx.Err()
		case <-time.After(u.retry):
		}
	}
}

func (u *Updater) trySettle(ctx context.Context, entry *journal) (updateipc.Outcome, error) {
	if err := u.host.EndTrial(ctx); err != nil {
		return "", err
	}
	if entry.failedStart {
		if err := u.disown(ctx, entry); err != nil {
			return "", err
		}
	}
	if started, err := u.host.LastStart(ctx); err != nil {
		return "", err
	} else if started != entry.LastStart {
		return u.adopt(ctx, entry)
	}
	return u.undo(ctx, entry)
}

// adopt keeps a server that something else started since the updater stopped it:
// a person, the job that runs at boot, or this updater just before it was cut
// off. People may have used it, so its database is never replaced, even if it
// doesn't answer now.
func (u *Updater) adopt(ctx context.Context, entry *journal) (updateipc.Outcome, error) {
	if err := u.host.Keep(ctx); err != nil {
		return "", err
	}
	version, err := u.host.Serving(ctx)
	if err != nil {
		return "", fmt.Errorf("the server was started since the update began, so its data stays as it is: %w", err)
	}
	if newer(entry.Version, version) {
		return updateipc.RolledBack, u.record(nil)
	}
	u.tidy(ctx, entry.Old.ID)
	return updateipc.Installed, nil
}

// undo puts the old version and its database back. It is safe to repeat.
func (u *Updater) undo(ctx context.Context, entry *journal) (updateipc.Outcome, error) {
	if entry.Phase == switching {
		if err := u.host.Stop(ctx); err != nil {
			return "", err
		}
		// That may have stopped a server that someone started a moment ago.
		if started, err := u.host.LastStart(ctx); err != nil {
			return "", err
		} else if started != entry.LastStart {
			return u.adopt(ctx, entry)
		}
	}
	// Now the name, so that from here on docker compose up starts the old
	// version, whoever runs it. The restore also needs the old version: it tries
	// the backup out, which can fail with a new one that doesn't work.
	if err := u.host.Tag(ctx, entry.Old.ID, entry.Old.Name); err != nil {
		return "", err
	}
	// The job at boot may have been faster, and started another version. If it
	// started the old one just now, that either serves people, and then its hold
	// on the database makes the restore fail, or it can't read this database.
	started, err := u.host.LastStart(ctx)
	if err != nil {
		return "", err
	}
	if started != entry.LastStart {
		if now, err := u.host.Image(ctx, service); err != nil || now.ID != entry.Old.ID {
			return u.adopt(ctx, entry)
		}
	}
	if entry.Phase == switching {
		if err := u.host.Restore(ctx, entry.Backup); err != nil {
			return "", fmt.Errorf("restore the database: %w", err)
		}
		// Written down before anyone can use the restored database, so that it
		// is not replaced again.
		if err := u.advance(entry, stopping, entry.LastStart); err != nil {
			return "", err
		}
	}
	if err := u.host.Start(ctx, ""); err != nil {
		return "", fmt.Errorf("start the previous version: %w", err)
	}
	if err := u.host.PruneBackups(ctx); err != nil {
		u.log.Warn("could not delete old backups", "error", err)
	}
	return updateipc.RolledBack, u.record(nil)
}

// tidy keeps one previous image and a few backups. The update already worked,
// so what can't be cleaned up is only logged.
func (u *Updater) tidy(ctx context.Context, replaced string) {
	u.mu.Lock()
	older := u.memory.Previous
	u.memory.Previous = replaced
	u.memory.Journal = nil
	err := u.store.save(u.memory)
	u.mu.Unlock()
	if older != "" && older != replaced {
		err = errors.Join(err, u.host.Forget(ctx, older))
	}
	if err = errors.Join(err, u.host.PruneBackups(ctx)); err != nil {
		u.log.Warn("could not clean up after the update", "error", err)
	}
}

// Recover finishes with an install that a restart cut off. The updater reports
// it as an install that is rolling back until ctx ends or it is done.
func (u *Updater) Recover(ctx context.Context) {
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.memory.Journal == nil {
		return
	}
	entry := *u.memory.Journal
	u.status.State, u.status.Version, u.status.Step = updateipc.Installing, entry.Version, updateipc.RollingBack
	u.jobs.Go(func() {
		if entry.Phase == done {
			u.tidy(ctx, entry.Old.ID)
			u.finish(entry.Version, updateipc.Installed)
			return
		}
		u.log.Info("finishing with an update that was cut off", "version", entry.Version)
		if outcome, err := u.settle(ctx, &entry); err == nil {
			u.finish(entry.Version, outcome)
		}
	})
}

// advance moves an install on, once that is written down. Until then entry
// stays as it was, so a retry repeats the step it stands for.
func (u *Updater) advance(entry *journal, to phase, started string) error {
	next := *entry
	next.Phase, next.LastStart = to, started
	if err := u.record(&next); err != nil {
		return err
	}
	*entry = next
	return nil
}

// record writes the journal down before the host changes. Nil clears it.
func (u *Updater) record(entry *journal) error {
	u.mu.Lock()
	defer u.mu.Unlock()
	next := u.memory
	next.Journal = nil
	if entry != nil {
		kept := *entry
		next.Journal = &kept
	}
	if err := u.store.save(next); err != nil {
		return err
	}
	u.memory = next
	return nil
}
