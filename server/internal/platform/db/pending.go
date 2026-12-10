package db

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

// pendingMarker names the snapshot to roll back to while a migration runs.
// Goose commits each migration separately, so a crash mid-upgrade can leave
// a partly migrated schema that neither the old nor the new server should
// build on. The next start rolls back to the marked snapshot first.
const pendingMarker = "migration-in-progress"

var snapshotName = regexp.MustCompile(`^` + snapshotPrefix + `\d{8}T\d{6}\.\d{9}Z-v\d+-to-v\d+\.db$`)

func backupDir(dbPath string) string {
	return filepath.Join(filepath.Dir(dbPath), "backups")
}

// markPending records snapshot as the rollback point, durably.
func markPending(dir, snapshot string) error {
	tmp, err := os.CreateTemp(dir, ".pending-*")
	if err != nil {
		return err
	}
	defer func() { _ = os.Remove(tmp.Name()) }()
	_, writeErr := tmp.WriteString(filepath.Base(snapshot) + "\n")
	var syncErr error
	if writeErr == nil {
		syncErr = tmp.Sync()
	}
	if err := errors.Join(writeErr, syncErr, tmp.Close()); err != nil {
		return err
	}
	if err := os.Rename(tmp.Name(), filepath.Join(dir, pendingMarker)); err != nil {
		return err
	}
	return syncDirectory(dir)
}

// clearPending removes the rollback marker, durably.
func clearPending(dir string) error {
	if err := os.Remove(filepath.Join(dir, pendingMarker)); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return syncDirectory(dir)
}

// recoverInterruptedMigration rolls back a migration that never finished.
// The caller holds the database lock and has no connections open.
func recoverInterruptedMigration(dbPath string) error {
	dir := backupDir(dbPath)
	if info, err := os.Stat(dir); errors.Is(err, os.ErrNotExist) || (err == nil && !info.IsDir()) {
		return nil // No backups directory, so no marker. Snapshotting reports a broken one.
	}
	data, err := os.ReadFile(filepath.Join(dir, pendingMarker)) //nolint:gosec // inside the data directory
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return fmt.Errorf("read interrupted migration marker: %w", err)
	}
	name := strings.TrimSpace(string(data))
	if !snapshotName.MatchString(name) {
		return errors.New("interrupted migration marker names no valid snapshot")
	}
	if err := rollBack(filepath.Join(dir, name), dbPath); err != nil {
		return fmt.Errorf("roll back an interrupted migration: %w", err)
	}
	return clearPending(dir)
}
