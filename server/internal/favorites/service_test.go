package favorites

import (
	"context"
	"errors"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type fakeCatalog struct{}

func (fakeCatalog) Items(_ context.Context, albums, books, tracks []string) (Items, error) {
	items := Items{Albums: map[string]apigen.LibraryAlbum{}, Books: map[string]apigen.LibraryBook{}, Tracks: map[string]apigen.LibraryTrack{}}
	for _, id := range albums {
		if id == "album" {
			items.Albums[id] = apigen.LibraryAlbum{Id: id}
		}
	}
	for _, id := range books {
		if id == "book" {
			items.Books[id] = apigen.LibraryBook{Id: id}
		}
	}
	for _, id := range tracks {
		if id == "track" {
			items.Tracks[id] = apigen.LibraryTrack{Id: id}
		}
	}
	return items, nil
}

func TestAddListRemove(t *testing.T) {
	database, err := db.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	if _, err := database.ExecContext(t.Context(), `INSERT INTO profiles VALUES ('p', 'Test', 'test', 'member', 1, 1)`); err != nil {
		t.Fatal(err)
	}
	svc := New(database, fakeCatalog{})
	ctx := t.Context()
	for _, add := range []struct {
		kind Kind
		id   string
		want error
	}{
		{Album, "album", nil}, {Track, "track", nil}, {Book, "book", nil},
		{Album, "track", ErrNotInLibrary}, {"artist", "x", ErrInvalidKind},
	} {
		if err := svc.Add(ctx, "p", add.kind, add.id); !errors.Is(err, add.want) {
			t.Errorf("Add(%s, %s) = %v, want %v", add.kind, add.id, err, add.want)
		}
	}
	list, items, err := svc.List(ctx, "p")
	if err != nil || len(list) != 3 || len(items.Albums) != 1 || len(items.Books) != 1 || len(items.Tracks) != 1 {
		t.Fatalf("List = %+v, %+v, %v", list, items, err)
	}
	if err := svc.Remove(ctx, "p", Album, "album"); err != nil {
		t.Fatal(err)
	}
	if list, _, _ := svc.List(ctx, "p"); len(list) != 2 {
		t.Fatalf("after remove = %+v", list)
	}
}
