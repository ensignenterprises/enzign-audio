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
	Stop(ctx context.Context) error
	Backup(ctx context.Context, file string) error
	Restore(ctx context.Context, file string) error
	PruneBackups(ctx context.Context) error
	Trial(ctx context.Context, version string, playable bool) error
	EndTrial(ctx context.Context) error
	Start(ctx context.Context, version string) error
}

// errUndone reports an install that failed and was undone.
var errUndone = errors.New("updater: the previous version is back")

// install replaces the running server with release. On failure it puts the old
// version back, unless ctx ended: then the updater is stopping, and undoes the
// install when it next starts.
func (u *Updater) install(ctx context.Context, release Release) error {
	old, err := u.host.Image(ctx, service)
	if err != nil {
		return err
	}
	id, err := u.host.Pull(ctx, release.Ref())
	if err != nil {
		return err
	}
	playable := u.host.Playable(ctx)
	entry := &journal{
		Phase: stopping, Version: release.Version, Old: old,
		Backup: backupPrefix + u.now().UTC().Format("20060102-150405") + ".db",
	}
	if err := u.record(entry); err != nil {
		return err
	}
	if err := u.change(ctx, entry, id, playable); err != nil {
		if ctx.Err() != nil {
			return err
		}
		u.setStep(updateipc.RollingBack)
		if stopped := u.undoFully(ctx, entry); stopped != nil {
			return errors.Join(err, stopped)
		}
		return errors.Join(errUndone, err)
	}
	u.tidy(ctx, old.ID)
	return nil
}

// change does the steps that undo can take back.
func (u *Updater) change(ctx context.Context, entry *journal, id string, playable bool) error {
	u.setStep(updateipc.BackingUp)
	if err := u.host.Stop(ctx); err != nil {
		return err
	}
	if err := u.host.Backup(ctx, entry.Backup); err != nil {
		return fmt.Errorf("back up the database: %w", err)
	}
	entry.Phase = switching
	if err := u.record(entry); err != nil {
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
		return fmt.Errorf("start the new version: %w", err)
	}
	entry.Phase = done
	return u.record(entry)
}

// undo puts the old version and its database back. It is safe to repeat, and
// the journal stays until it worked.
func (u *Updater) undo(ctx context.Context, entry *journal) error {
	if err := u.host.EndTrial(ctx); err != nil {
		return err
	}
	if entry.Phase == switching {
		if err := u.host.Stop(ctx); err != nil {
			return err
		}
		if err := u.host.Tag(ctx, entry.Old.ID, entry.Old.Name); err != nil {
			return err
		}
		if err := u.host.Restore(ctx, entry.Backup); err != nil {
			return fmt.Errorf("restore the database: %w", err)
		}
		// Whatever happens next, the restored database must not be replaced
		// again: people may use it as soon as the server starts.
		entry.Phase = stopping
		if err := u.record(entry); err != nil {
			return err
		}
	}
	if err := u.host.Start(ctx, ""); err != nil {
		return fmt.Errorf("start the previous version: %w", err)
	}
	return u.record(nil)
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

// undoFully retries undo until it works or ctx ends. After a reboot the disks
// or the network may not be there yet.
func (u *Updater) undoFully(ctx context.Context, entry *journal) error {
	for {
		err := u.undo(ctx, entry)
		if err == nil {
			return nil
		}
		u.log.Warn("could not undo the update yet", "error", err)
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(u.retry):
		}
	}
}

// Recover finishes with an install that a restart cut off. The updater reports
// it as an install that is rolling back until ctx ends or it is done.
func (u *Updater) Recover(ctx context.Context) {
	u.mu.Lock()
	defer u.mu.Unlock()
	entry := u.memory.Journal
	if entry == nil {
		return
	}
	u.status.State, u.status.Version, u.status.Step = updateipc.Installing, entry.Version, updateipc.RollingBack
	u.jobs.Go(func() {
		if entry.Phase == done {
			u.tidy(ctx, entry.Old.ID)
			u.finish(entry.Version, updateipc.Installed)
			return
		}
		u.log.Info("undoing an update that was cut off", "version", entry.Version)
		if u.undoFully(ctx, entry) == nil {
			u.finish(entry.Version, updateipc.RolledBack)
		}
	})
}

// record writes the journal down before the host changes. Nil clears it.
func (u *Updater) record(entry *journal) error {
	u.mu.Lock()
	defer u.mu.Unlock()
	if entry != nil {
		kept := *entry
		entry = &kept
	}
	u.memory.Journal = entry
	return u.store.save(u.memory)
}
