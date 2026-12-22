package media

import (
	"context"
	"errors"
	"testing"
	"testing/synctest"
	"time"
)

func newVoiceJobs(t *testing.T, slots int) *voiceService {
	t.Helper()
	ctx, cancel := context.WithCancel(t.Context())
	v := &voiceService{ctx: ctx, cancel: cancel, slots: make(chan struct{}, slots), jobs: make(map[string]*voiceJob), unheard: make(map[string]voiceFailure)}
	t.Cleanup(func() { _ = v.close(context.WithoutCancel(t.Context())) })
	return v
}

// blocked is work that ends when it is released or cancelled.
type blocked struct {
	runs    int
	release chan struct{}
	ended   error
}

func (b *blocked) work(ctx context.Context) ([]byte, error) {
	b.runs++
	select {
	case <-b.release:
	case <-ctx.Done():
		b.ended = ctx.Err()
	}
	return []byte("audio"), b.ended
}

func wait(v *voiceService, ctx context.Context, name string, urgent bool, job *blocked) error {
	_, err := v.share(ctx, name, urgent, job.work)
	return err
}

func TestListenersShareOneCleaning(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		v := newVoiceJobs(t, 1)
		job := &blocked{release: make(chan struct{})}
		results := make(chan error, 3)
		for range 3 {
			go func() { results <- wait(v, t.Context(), "section", true, job) }()
		}
		synctest.Wait()
		close(job.release)
		for range 3 {
			if err := <-results; err != nil {
				t.Fatal(err)
			}
		}
		if job.runs != 1 {
			t.Fatalf("the section was cleaned %d times", job.runs)
		}
	})
}

func TestStartedSectionOutlivesAPlayerThatTimesOut(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		v := newVoiceJobs(t, 1)
		job, waiting := &blocked{release: make(chan struct{})}, &blocked{release: make(chan struct{})}
		player, leave := context.WithTimeout(t.Context(), time.Second)
		defer leave()
		results := make(chan error, 2)
		go func() { results <- wait(v, player, "started", true, job) }()
		synctest.Wait()
		go func() { results <- wait(v, player, "waiting", true, waiting) }()
		for range 2 {
			if err := <-results; !errors.Is(err, context.DeadlineExceeded) {
				t.Fatalf("the player got %v", err)
			}
		}
		synctest.Wait()
		if job.ended != nil {
			t.Fatal("work that had started was thrown away")
		}
		close(job.release)
		synctest.Wait()
		if waiting.runs != 0 {
			t.Fatal("a section nobody waits for was cleaned")
		}
		if len(v.jobs) != 0 || len(v.slots) != 0 {
			t.Fatalf("%d jobs and %d slots are left", len(v.jobs), len(v.slots))
		}
	})
}

func TestFailureReachesTheNextListener(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		v := newVoiceJobs(t, 1)
		job := &blocked{release: make(chan struct{})}
		player, leave := context.WithTimeout(t.Context(), voiceReadyWait)
		defer leave()
		if err := wait(v, player, "section", true, job); !errors.Is(err, context.DeadlineExceeded) {
			t.Fatalf("the first listener got %v", err)
		}
		time.Sleep(voiceTimeout - voiceReadyWait) // The job runs out of time with nobody there.
		synctest.Wait()
		if err := wait(v, t.Context(), "section", true, job); !errors.Is(err, errVoice) {
			t.Fatalf("the next listener got %v", err)
		}
		close(job.release)
		if err := wait(v, t.Context(), "section", true, &blocked{release: job.release}); err != nil {
			t.Fatalf("asking again did not try again: %v", err)
		}
	})
}

func TestOldFailureIsForgotten(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		v := newVoiceJobs(t, 1)
		job := &blocked{release: make(chan struct{})}
		player, leave := context.WithTimeout(t.Context(), voiceReadyWait)
		defer leave()
		_ = wait(v, player, "section", true, job)
		time.Sleep(voiceTimeout + voiceRecent)
		close(job.release)
		if err := wait(v, t.Context(), "section", true, &blocked{release: job.release}); err != nil {
			t.Fatalf("a listener got an old failure: %v", err)
		}
	})
}

func TestListenerGoesAheadOfTheRest(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		v := newVoiceJobs(t, 1)
		rest, stop := context.WithCancel(t.Context())
		v.rest = &voiceRest{recording: &voiceRecording{}, cancel: stop}
		background := &blocked{release: make(chan struct{})}
		done := make(chan error, 1)
		go func() { done <- wait(v, rest, "later section", false, background) }()
		synctest.Wait()
		listener := &blocked{release: make(chan struct{})}
		close(listener.release)
		if err := wait(v, t.Context(), "this section", true, listener); err != nil {
			t.Fatal(err)
		}
		if err := <-done; !errors.Is(err, context.Canceled) || background.ended == nil {
			t.Fatalf("background cleaning kept its slot: %v", err)
		}
	})
}

func TestNextFileWaitsForTheOneBeingHeard(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		v := newVoiceJobs(t, 1)
		v.slots <- struct{}{} // Keep the workers from starting on a section.
		v.store = &voiceStore{dir: t.TempDir(), limit: 1 << 40, known: make(map[string]voiceDetails)}
		recording := func(key string) *voiceRecording {
			return &voiceRecording{key: key, voiceDetails: voiceDetails{Samples: 9 * voiceSection}}
		}
		current := func() string {
			v.mu.Lock()
			defer v.mu.Unlock()
			return v.rest.recording.key
		}
		v.cleanRest(recording("heard"), 1, true)
		v.cleanRest(recording("next"), 0, false)
		if current() != "heard" {
			t.Fatal("reading ahead took over from the file being heard")
		}
		time.Sleep(voiceTurn)
		v.cleanRest(recording("next"), 1, false)
		if current() != "next" {
			t.Fatal("the file being heard now has to wait")
		}
		v.cleanRest(recording("chosen"), 0, true)
		if current() != "chosen" {
			t.Fatal("a listener's own choice has to wait")
		}
	})
}

func TestReadingTheStartDoesNotMoveTheWork(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		v := newVoiceJobs(t, 1)
		v.slots <- struct{}{} // Keep the workers from starting on a section.
		store, err := openVoiceStore(t.TempDir(), 1<<40)
		if err != nil {
			t.Fatal(err)
		}
		v.store = store
		recording := &voiceRecording{key: "recording", voiceDetails: voiceDetails{Samples: 30 * voiceSection}}
		for _, section := range []int{0, 20} {
			store.save(recording, section, make([]byte, voiceSectionBytes))
		}
		next := func(section int) int {
			if _, err := v.read(t.Context(), recording, section); err != nil {
				t.Fatal(err)
			}
			v.mu.Lock()
			defer v.mu.Unlock()
			return v.rest.next
		}
		v.cleanRest(recording, 14, true)
		if got := next(0); got != 14 {
			t.Fatalf("a player that read the header moved the work to section %d", got)
		}
		if got := next(20); got != 21 {
			t.Fatalf("a listener at section 20 gets section %d next", got)
		}
	})
}
