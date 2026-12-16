package progress

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

type everything struct{}

func (everything) Items(_ context.Context, albums, books, tracks []string) (Items, error) {
	items := Items{Albums: map[string]apigen.LibraryAlbum{}, Books: map[string]apigen.LibraryBook{}, Tracks: map[string]apigen.LibraryTrack{}}
	for _, id := range albums {
		items.Albums[id] = apigen.LibraryAlbum{Id: id}
	}
	for _, id := range books {
		items.Books[id] = apigen.LibraryBook{Id: id}
	}
	book := "book"
	for _, id := range tracks {
		items.Tracks[id] = apigen.LibraryTrack{Id: id, BookId: &book}
	}
	return items, nil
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
	return New(database, everything{})
}

func TestFutureClocksCountAsNow(t *testing.T) {
	svc := openService(t)
	now := time.Date(2026, 3, 1, 12, 0, 0, 0, time.UTC)
	svc.now = func() time.Time { return now }
	p, err := svc.Save(t.Context(), "p", Book, "book", Update{TrackID: "part", PositionMs: 1, UpdatedAt: now.Add(time.Hour)})
	if err != nil || !p.UpdatedAt.Equal(now) {
		t.Fatalf("future save = %+v, %v", p, err)
	}
	// A device with a correct clock can still overwrite it a moment later.
	now = now.Add(time.Second)
	p, err = svc.Save(t.Context(), "p", Book, "book", Update{TrackID: "part", PositionMs: 2})
	if err != nil || p.PositionMs != 2 {
		t.Fatalf("later save = %+v, %v", p, err)
	}
}

func TestRecentsKeepTheNewest(t *testing.T) {
	svc := openService(t)
	base := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	for i := range MaxRecents + 5 {
		if err := svc.MarkPlayed(t.Context(), "p", Album, fmt.Sprint("album-", i), base.Add(time.Duration(i)*time.Minute)); err != nil {
			t.Fatal(err)
		}
	}
	list, _, err := svc.Recents(t.Context(), "p", MaxRecents)
	if err != nil || len(list) != MaxRecents || list[0].ItemID != fmt.Sprint("album-", MaxRecents+4) {
		t.Fatalf("recents = %d items, first %+v, %v", len(list), list[0], err)
	}
	// An older play does not move an item back.
	if err := svc.MarkPlayed(t.Context(), "p", Album, list[0].ItemID, base); err != nil {
		t.Fatal(err)
	}
	again, _, _ := svc.Recents(t.Context(), "p", 1)
	if !again[0].PlayedAt.Equal(list[0].PlayedAt) {
		t.Fatalf("older play moved the item: %+v", again[0])
	}
}

func TestQueueValidation(t *testing.T) {
	svc := openService(t)
	q := apigen.QueueSnapshot{TrackIds: []string{"a", "b"}, PlaybackRate: 1, RepeatMode: apigen.QueueSnapshotRepeatModeOff}
	for _, mutate := range []func(*apigen.QueueSnapshot){
		func(v *apigen.QueueSnapshot) { v.Index = -1 },
		func(v *apigen.QueueSnapshot) { v.PositionMs = -1 },
		func(v *apigen.QueueSnapshot) { v.TrackIds = make([]string, 501) },
		func(v *apigen.QueueSnapshot) { v.PlaybackRate = 5 },
		func(v *apigen.QueueSnapshot) { v.RepeatMode = "invalid" },
	} {
		invalid := q
		mutate(&invalid)
		if err := svc.saveQueue(t.Context(), "p", invalid); !errors.Is(err, errInvalidQueue) {
			t.Fatalf("invalid queue: %v", err)
		}
	}
	book := "other"
	q.BookId = &book
	if err := svc.saveQueue(t.Context(), "p", q); !errors.Is(err, ErrNotInLibrary) {
		t.Fatalf("wrong book: %v", err)
	}
	book = "book"
	if err := svc.saveQueue(t.Context(), "p", q); err != nil {
		t.Fatal(err)
	}
}

func TestBookmarkLimits(t *testing.T) {
	svc := openService(t)
	save := func(label, note string) error {
		return svc.saveBookmark(t.Context(), "p", "book", "id", &apigen.SpokenPosition{TrackId: "t", Label: label, Note: note})
	}
	label, note := strings.Repeat("é", 160), strings.Repeat("ñ", 4096)
	if err := save(label, note); err != nil {
		t.Fatal(err)
	}
	if !errors.Is(save(label+"a", note), errBookmark) || !errors.Is(save(label, note+"b"), errBookmark) {
		t.Fatal("accepted an oversized bookmark")
	}
}
