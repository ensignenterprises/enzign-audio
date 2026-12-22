package media

import (
	"context"
	"time"
)

// voiceRest cleans the rest of the recording that was listened to last, so
// that it plays and skips without waiting next time.
type voiceRest struct {
	recording *voiceRecording
	cancel    context.CancelFunc
	// next is the section after the one being listened to.
	next int
	// played is when a player last read the recording.
	played time.Time
	// claimed holds the sections a worker is on.
	claimed map[int]bool
	workers int
}

// voiceWindow is how far ahead a recording is cleaned if all of it would not
// fit in the store.
const voiceWindow = 30

// voiceTurn is how long a recording keeps its turn after a player last read
// it, because players also read the start of the file that comes next.
const voiceTurn = 30 * time.Second

// cleanRest cleans from a section to the end, then what comes before it.
func (v *voiceService) cleanRest(recording *voiceRecording, from int, chosen bool) {
	v.mu.Lock()
	defer v.mu.Unlock()
	if v.ctx.Err() != nil || !v.store.writable() {
		return
	}
	if rest := v.rest; rest != nil && rest.recording.key == recording.key {
		rest.next, rest.played = from, time.Now()
		return
	} else if rest != nil {
		if !chosen && time.Since(rest.played) < voiceTurn {
			return
		}
		rest.cancel()
	}
	ctx, cancel := context.WithCancel(v.ctx)
	rest := &voiceRest{
		recording: recording, cancel: cancel, next: from, played: time.Now(),
		claimed: make(map[int]bool), workers: cap(v.slots),
	}
	v.rest = rest
	for range rest.workers {
		v.wait.Go(func() { v.work(ctx, rest) })
	}
}

func (v *voiceService) work(ctx context.Context, rest *voiceRest) {
	defer func() {
		v.mu.Lock()
		defer v.mu.Unlock()
		if rest.workers--; rest.workers == 0 {
			rest.cancel()
			if v.rest == rest {
				v.rest = nil
			}
		}
	}()
	for ctx.Err() == nil {
		section, ok := v.claim(rest)
		if !ok {
			return
		}
		_, err := v.clean(ctx, rest.recording, section, false)
		v.mu.Lock()
		delete(rest.claimed, section)
		v.mu.Unlock()
		if err != nil || !v.store.writable() {
			return
		}
	}
}

// claim picks the next section that is neither stored nor being worked on.
func (v *voiceService) claim(rest *voiceRest) (int, bool) {
	v.mu.Lock()
	defer v.mu.Unlock()
	total := rest.recording.sections()
	count := total
	if int64(total)*voiceSectionBytes > v.store.limit/2 {
		count = min(voiceWindow, max(0, total-rest.next))
	}
	for i := range count {
		section := (rest.next + i) % total
		if !rest.claimed[section] && !v.store.has(rest.recording, section) {
			rest.claimed[section] = true
			return section, true
		}
	}
	return 0, false
}

func (v *voiceService) pauseRest() {
	v.mu.Lock()
	defer v.mu.Unlock()
	if v.rest != nil {
		v.rest.cancel()
		v.rest = nil
	}
}
