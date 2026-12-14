package playlists

import (
	"context"
	"errors"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type allTracks struct{}

func (allTracks) Tracks(_ context.Context, ids []string) (map[string]apigen.LibraryTrack, error) {
	found := map[string]apigen.LibraryTrack{}
	for _, id := range ids {
		if !strings.HasPrefix(id, "missing") {
			found[id] = apigen.LibraryTrack{Id: id}
		}
	}
	return found, nil
}

func openService(t *testing.T) *Service {
	t.Helper()
	database, err := db.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	if _, err := database.ExecContext(t.Context(), `INSERT INTO profiles VALUES ('p', 'Test', 'test', 'member', 1, 1)`); err != nil {
		t.Fatal(err)
	}
	return New(database, allTracks{})
}

func TestNamesAndLimits(t *testing.T) {
	svc := openService(t)
	ctx := t.Context()
	for _, name := range []string{"", " ", strings.Repeat("x", 101), "bad\nname", "bad\xff"} {
		if _, err := svc.Create(ctx, "p", name, nil); !errors.Is(err, ErrInvalidName) {
			t.Errorf("Create(%q) = %v", name, err)
		}
	}
	d, err := svc.Create(ctx, "p", "  Test List  ", nil)
	if err != nil || d.Playlist.Name != "Test List" {
		t.Fatalf("Create = %+v, %v", d.Playlist, err)
	}
	if _, err := svc.Add(ctx, "p", d.Playlist.ID, []string{"missing-1"}, nil); !errors.Is(err, ErrTrackNotFound) {
		t.Fatalf("Add missing = %v", err)
	}
	full := make([]string, MaxItems)
	for i := range full {
		full[i] = "t"
	}
	if _, err := svc.Add(ctx, "p", d.Playlist.ID, full, nil); err != nil {
		t.Fatalf("Add %d = %v", MaxItems, err)
	}
	if _, err := svc.Add(ctx, "p", d.Playlist.ID, []string{"t"}, nil); !errors.Is(err, ErrTooMany) {
		t.Fatalf("Add past the limit = %v", err)
	}
}

func TestConcurrentAddsKeepEveryItem(t *testing.T) {
	svc := openService(t)
	ctx := t.Context()
	d, err := svc.Create(ctx, "p", "Test", nil)
	if err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	for range 8 {
		wg.Go(func() {
			if _, err := svc.Add(ctx, "p", d.Playlist.ID, []string{"t"}, new(0)); err != nil {
				t.Error(err)
			}
		})
	}
	wg.Wait()
	got, err := svc.Get(ctx, "p", d.Playlist.ID)
	if err != nil || len(got.Items) != 8 {
		t.Fatalf("items = %d, %v", len(got.Items), err)
	}
}
