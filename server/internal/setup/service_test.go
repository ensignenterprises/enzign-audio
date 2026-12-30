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
	svc.Connect(Host{Library: noLibrary{}, Apply: func(_ context.Context, from, to Settings) error {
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
