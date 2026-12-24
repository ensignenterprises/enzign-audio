package app

import (
	"bytes"
	"errors"
	"log/slog"
	"net/netip"
	"path/filepath"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
	"github.com/ensignenterprises/enzign-audio/server/internal/profiles"
)

func TestStartupBootstrapsLocalAdminOnce(t *testing.T) {
	path := filepath.Join(t.TempDir(), "test.db")
	var logs bytes.Buffer
	log := slog.New(slog.NewTextHandler(&logs, nil))
	const firstName, secondName = "Test First Owner", "Test Second Owner"
	start := func(name string) profiles.Profile {
		t.Helper()
		cfg, err := config.Load([]string{"-data-dir", t.TempDir(), "-owner-name", name}, func(string) string { return "" })
		if err != nil {
			t.Fatal(err)
		}
		database, err := db.Open(path)
		if err != nil {
			t.Fatal(err)
		}
		defer func() {
			if err := database.Close(); err != nil {
				t.Error(err)
			}
		}()
		application, err := New(t.Context(), cfg, log, database, netip.AddrPort{})
		if err != nil {
			t.Fatal(err)
		}
		defer func() {
			if err := application.Close(t.Context()); err != nil {
				t.Error(err)
			}
		}()
		got, err := profiles.New(database).List(t.Context())
		if err != nil || len(got) != 1 || got[0].Role != profiles.Admin {
			t.Fatalf("profiles after startup = %+v, %v, want one admin", got, err)
		}
		return got[0]
	}
	first := start(firstName)
	if first.DisplayName != firstName {
		t.Fatalf("first admin display name = %q, want %q", first.DisplayName, firstName)
	}
	if again := start(secondName); again != first {
		t.Fatalf("admin after restart = %+v, want %+v", again, first)
	}
	for _, name := range []string{firstName, secondName} {
		if strings.Contains(logs.String(), name) {
			t.Errorf("startup logs include profile name %q", name)
		}
	}
}

func TestStartupFailsWhenOwnerCannotBeCreated(t *testing.T) {
	database, err := db.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.OwnerName = " "
	application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{})
	if application != nil || !errors.Is(err, profiles.ErrInvalidName) {
		t.Fatalf("New = %v, %v, want no app and ErrInvalidName", application, err)
	}
	if got, err := profiles.New(database).List(t.Context()); err != nil || len(got) != 0 {
		t.Fatalf("failed startup left profiles %+v, %v", got, err)
	}
}

func TestUnusedOwnerNameDoesNotBlockRestart(t *testing.T) {
	database, err := db.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	if err := profiles.New(database).EnsureOwner(t.Context(), "Test Owner"); err != nil {
		t.Fatal(err)
	}
	cfg, err := config.Load([]string{"-data-dir", t.TempDir(), "-owner-name", " "}, func(string) string { return "" })
	if err != nil {
		t.Fatalf("config rejected an owner name it may never use: %v", err)
	}
	application, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{})
	if err != nil {
		t.Fatalf("restart with an unused invalid owner name: %v", err)
	}
	if err := application.Close(t.Context()); err != nil {
		t.Error(err)
	}
}
