package db

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

// Every replacement of the database file (rolling back a failed migration,
// or Restore) goes through a pending install. A prepared file is placed next
// to the database, then a marker naming it is written durably, then the swap
// happens. If anything stops partway, the next start finishes the swap, so
// the outcome never depends on where a crash landed.
//
// The marker is `<db>.install`, so databases sharing a directory don't share
// markers. The prepared file is `<db>.install-<name>`, on the same filesystem
// as the database, so the swap is one rename and needs no free space.

func installMarker(dbPath string) string { return dbPath + ".install" }

func installPrefix(dbPath string) string { return filepath.Base(dbPath) + ".install-" }

func backupDir(dbPath string) string {
	return filepath.Join(filepath.Dir(dbPath), "backups")
}

// markInstall records that staged, a file next to dbPath, is to replace it.
func markInstall(dbPath, staged string) error {
	if filepath.Dir(staged) != filepath.Dir(dbPath) || !strings.HasPrefix(filepath.Base(staged), installPrefix(dbPath)) {
		return errors.New("prepared database file must sit next to the database")
	}
	tmp, err := os.CreateTemp(filepath.Dir(dbPath), ".install-marker-*")
	if err != nil {
		return err
	}
	defer func() { _ = os.Remove(tmp.Name()) }()
	_, writeErr := tmp.WriteString(filepath.Base(staged) + "\n")
	var syncErr error
	if writeErr == nil {
		syncErr = tmp.Sync()
	}
	if err := errors.Join(writeErr, syncErr, tmp.Close()); err != nil {
		return err
	}
	if err := os.Rename(tmp.Name(), installMarker(dbPath)); err != nil {
		return err
	}
	return syncDirectory(filepath.Dir(dbPath))
}

// finishInstall completes a recorded install, if any. It is safe to repeat:
// a marker whose prepared file is gone was already installed. The caller
// holds the database lock with no connections open.
func finishInstall(dbPath string) error {
	data, err := os.ReadFile(installMarker(dbPath))
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return fmt.Errorf("read install marker: %w", err)
	}
	name := strings.TrimSpace(string(data))
	if name == "" {
		return clearInstall(dbPath)
	}
	if !strings.HasPrefix(name, installPrefix(dbPath)) || strings.ContainsAny(name, `/\`) {
		return errors.New("install marker names an unexpected file")
	}
	staged := filepath.Join(filepath.Dir(dbPath), name)
	if _, err := os.Lstat(staged); errors.Is(err, os.ErrNotExist) { //nolint:gosec // name validated above
		return clearInstall(dbPath)
	}
	// Drop the old sidecars first: a WAL left beside the new file would be
	// replayed into it. Until the rename, the marker brings us back here.
	for _, sidecar := range sidecars[1:] {
		if err := os.Remove(dbPath + sidecar); err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
	}
	if err := os.Rename(staged, dbPath); err != nil { //nolint:gosec // name validated above
		return err
	}
	if err := syncDirectory(filepath.Dir(dbPath)); err != nil {
		return err
	}
	return clearInstall(dbPath)
}

// clearInstall cancels or completes a recorded install. It empties the
// marker with a file sync first, which is durable on every platform, and an
// empty marker means nothing is pending. Removing it is then housekeeping.
func clearInstall(dbPath string) error {
	marker := installMarker(dbPath)
	f, err := os.OpenFile(marker, os.O_WRONLY|os.O_TRUNC, 0) //nolint:gosec // next to the database
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	if err := errors.Join(f.Sync(), f.Close()); err != nil {
		return err
	}
	_ = os.Remove(marker)
	_ = syncDirectory(filepath.Dir(dbPath))
	return nil
}
