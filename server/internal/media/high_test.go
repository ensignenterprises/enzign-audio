package media

import (
	"context"
	"fmt"
	"slices"
	"testing"
	"time"
)

// Tracks that can't be opened, noting what was asked for.
type missingTracks struct {
	asked chan string
	next  chan struct{}
}

func (m missingTracks) OpenTrack(ctx context.Context, id string) (Source, error) {
	m.asked <- id
	select {
	case <-m.next:
	case <-ctx.Done():
	}
	return Source{}, ErrNotFound
}

func TestCopiesAreMadeInTurn(t *testing.T) {
	tracks := missingTracks{make(chan string, 10), make(chan struct{})}
	service := &Service{tracks: tracks}
	if err := service.ConfigureHighQuality(t.Context(), t.TempDir(), 1<<20); err != nil {
		t.Fatal(err)
	}
	service.prepareHigh("1")
	made := []string{<-tracks.asked}
	// Someone skips far ahead, and their player asks for one again.
	for _, id := range []int{2, 3, 4, 5, 6, 5} {
		service.prepareHigh(fmt.Sprint(id))
	}
	for range 4 {
		tracks.next <- struct{}{}
		made = append(made, <-tracks.asked)
	}
	if want := []string{"1", "3", "4", "6", "5"}; !slices.Equal(made, want) {
		t.Fatalf("made %v, want %v", made, want)
	}
	// Stopping doesn't wait for the one being made.
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	if err := service.Close(ctx); err != nil {
		t.Fatal(err)
	}
}
