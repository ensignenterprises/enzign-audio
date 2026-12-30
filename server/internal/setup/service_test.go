package setup

import (
	"context"
	"errors"
	"log/slog"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type noLibrary struct{}

func (noLibrary) Summary(context.Context) (int, bool, error) { return 0, false, nil }
func (noLibrary) ReadableFolder(string) (string, bool)       { return "", false }
func (noLibrary) SuggestedMusic() string                     { return "" }

// A change that fails leaves the setting as it was, so trying again works.
func TestFailedChangeKeepsTheOldSetting(t *testing.T) {
	ctx := caller.With(t.Context(), caller.Caller{Kind: caller.LocalAdmin})
	database, err := db.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	cfg := config.Defaults()
	svc, err := Open(ctx, database, cfg, slog.New(slog.DiscardHandler))
	if err != nil {
		t.Fatal(err)
	}
	inUse := svc.Settings()
	var broken error
	svc.Connect(Host{Library: noLibrary{}, HomeAddress: func() (string, bool) { return "", false }, Apply: func(_ context.Context, from, to Settings) error {
		if from != inUse {
			t.Errorf("changing from %+v while %+v is in use", from, inUse)
		}
		if broken == nil {
			inUse = to
		}
		return broken
	}})
	off := false
	change := apigen.ServerSettingsChange{AwayFromHome: &off}
	broken = errors.New("synthetic failure")
	if err := svc.change(ctx, change); !errors.Is(err, broken) || !svc.Settings().AwayFromHome {
		t.Fatalf("failed change: %v, settings %+v", err, svc.Settings())
	}
	broken = nil
	if err := svc.change(ctx, change); err != nil || svc.Settings().AwayFromHome || inUse.AwayFromHome {
		t.Fatalf("second try: %v, settings %+v, in use %+v", err, svc.Settings(), inUse)
	}

	// Nothing stays in effect that was not saved.
	if err := database.Close(); err != nil {
		t.Fatal(err)
	}
	on := true
	if err := svc.change(ctx, apigen.ServerSettingsChange{AwayFromHome: &on}); err == nil || svc.Settings().AwayFromHome || inUse.AwayFromHome {
		t.Fatalf("change without a database: %v, in use %+v", err, inUse)
	}
}

func TestHomeMoveIsShownUntilSeen(t *testing.T) {
	ctx := caller.With(t.Context(), caller.Caller{Kind: caller.LocalAdmin})
	database, err := db.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	svc, err := Open(ctx, database, config.Defaults(), slog.New(slog.DiscardHandler))
	if err != nil {
		t.Fatal(err)
	}
	address, reachable, phones := "https://192.0.2.1:4533", true, false
	svc.Connect(Host{
		Library: noLibrary{}, Apply: func(context.Context, Settings, Settings) error { return nil },
		HomeAddress:    func() (string, bool) { return address, reachable },
		HomeOnlyPhones: func(context.Context) (bool, error) { return phones, nil },
	})
	check := func(step string, want bool) {
		t.Helper()
		if err := svc.NoteHome(ctx); err != nil {
			t.Fatal(err)
		}
		state, err := svc.state(ctx)
		if err != nil || *state.HomeMoved != want {
			t.Fatalf("%s: moved = %v, %v; want %v", step, *state.HomeMoved, err, want)
		}
	}
	check("first start", false)
	address = "https://192.0.2.2:4533"
	check("moved without phones", false)
	phones = true
	check("a phone paired", false)
	address = "https://192.0.2.3:4533"
	check("moved with a phone", true)
	reachable = false
	check("no network", false)
	reachable, address = true, "https://192.0.2.2:4533"
	check("back at the old address", false)
	address = "https://192.0.2.3:4533"
	check("moved again", true)
	seen := true
	if err := svc.change(ctx, apigen.ServerSettingsChange{HomeMoveSeen: &seen}); err != nil {
		t.Fatal(err)
	}
	check("seen", false)
}
