package media

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"sync"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/voiceclean"
)

const (
	errVoice Error = "The voice could not be cleaned"

	// VoiceCapability tells apps that this server can clean voices.
	VoiceCapability = "voice-cleanup"

	// A recording is cleaned in sections. Shorter ones start sooner, and
	// longer ones spend less work on the audio around them.
	voiceSection      = 10 * voiceclean.Rate
	voiceSectionBytes = voiceSection * 2
	voiceTimeout      = 3 * time.Minute
	voiceReadyWait    = 10 * time.Second
	// Playback starts smoothly with this much cleaned audio ahead.
	voiceHeadStart = 5 * voiceclean.Rate
	// An app that is still waiting asks again well within this time.
	voiceRecent = 30 * time.Second
	maxUnheard  = 100
)

// voiceService cleans speech recordings, the parts being listened to first.
type voiceService struct {
	tracks  TrackOpener
	ffmpeg  string
	cleaner *voiceclean.Cleaner
	store   *voiceStore
	// slots limits the processor time spent on cleaning.
	slots  chan struct{}
	ctx    context.Context
	cancel context.CancelFunc

	mu   sync.Mutex
	jobs map[string]*voiceJob
	// unheard holds failures that came after every listener had stopped
	// waiting. One who asks again right away gets them, instead of waiting
	// in vain for the next try.
	unheard map[string]voiceFailure
	rest    *voiceRest
	wait    sync.WaitGroup
}

// voiceRecording is one version of a track being cleaned.
type voiceRecording struct {
	id, stamp, key string
	voiceDetails
}

// voiceDetails is what is worked out once for a recording and stored.
type voiceDetails struct {
	Samples int64             `json:"samples"`
	Recipe  voiceclean.Recipe `json:"recipe"`
}

func (r *voiceRecording) sections() int {
	return int((r.Samples + voiceSection - 1) / voiceSection)
}

// voiceJob is work that several listeners can wait for. When none of them is
// left it is cancelled, unless a listener asked for it and it has already
// started: a player that timed out will ask for the same section again.
type voiceJob struct {
	cancel context.CancelFunc
	// waiting counts everyone who waits, and listeners only the urgent ones.
	waiting, listeners int
	asked, started     bool
	done               chan struct{}
	audio              []byte
	err                error
}

type voiceFailure struct {
	err error
	at  time.Time
}

// ConfigureVoice turns on voice cleanup if its program and model are
// installed, keeping up to limit bytes of cleaned audio in dir. Call once
// before serving.
func (s *Service) ConfigureVoice(parent context.Context, cleaner *voiceclean.Cleaner, dir string, limit int64) error {
	if limit <= 0 || !cleaner.Available() {
		return nil
	}
	store, err := openVoiceStore(dir, limit)
	if err != nil {
		return fmt.Errorf("open the cleaned voice folder: %w", err)
	}
	ctx, cancel := context.WithCancel(parent)
	s.voice = &voiceService{
		tracks: s.tracks, ffmpeg: s.ffmpeg, cleaner: cleaner, store: store,
		// Several sections at a time keep up on slow processors. Half of the
		// processor stays free for everything else.
		slots: make(chan struct{}, min(3, max(1, runtime.NumCPU()/2))),
		ctx:   ctx, cancel: cancel, jobs: make(map[string]*voiceJob), unheard: make(map[string]voiceFailure),
	}
	return nil
}

// CleansVoices reports whether voice cleanup is installed and turned on.
func (s *Service) CleansVoices() bool { return s.voice != nil }

func (v *voiceService) close(ctx context.Context) error {
	if v == nil {
		return nil
	}
	v.mu.Lock()
	v.cancel()
	v.mu.Unlock()
	done := make(chan struct{})
	go func() { v.wait.Wait(); close(done) }()
	select {
	case <-done:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

// prepare reports whether playback can start at a position, waiting a
// moment for it. Cleaning continues afterwards either way.
func (v *voiceService) prepare(ctx context.Context, id string, position time.Duration) (bool, error) {
	source, err := v.tracks.OpenTrack(ctx, id)
	if err != nil {
		return false, err
	}
	stamp, unchanged := voiceStamp(source), source.File.Unchanged()
	_ = source.File.Close()
	if !unchanged {
		return false, ErrChanged
	}
	brief, cancel := context.WithTimeout(ctx, voiceReadyWait)
	defer cancel()
	recording, err := v.open(brief, id, stamp)
	if err == nil {
		// Positions past the end count as the end.
		start := min(recording.Samples-1, int64(position.Seconds()*voiceclean.Rate))
		first, last := int(start/voiceSection), int(min(recording.Samples-1, start+voiceHeadStart)/voiceSection)
		// Players read the start of a file before they seek in it.
		err = v.cleanAll(brief, recording, slices.Compact([]int{first, last, 0}))
		v.cleanRest(recording, first, true)
	}
	if errors.Is(err, context.DeadlineExceeded) && ctx.Err() == nil {
		return false, nil
	}
	return err == nil, err
}

// cleanAll makes several sections at once and returns the first error. It
// waits for all of them, so that no failure is left for a later request.
func (v *voiceService) cleanAll(ctx context.Context, recording *voiceRecording, sections []int) error {
	results := make(chan error, len(sections))
	for _, section := range sections {
		go func() {
			_, err := v.clean(ctx, recording, section, true)
			results <- err
		}()
	}
	var first error
	for range sections {
		if err := <-results; first == nil {
			first = err
		}
	}
	return first
}

func voiceStamp(source Source) string {
	return fmt.Sprintf("%s:%d", source.Stamp, source.AudioStream)
}

// open returns a recording's details, working them out the first time.
func (v *voiceService) open(ctx context.Context, id, stamp string) (*voiceRecording, error) {
	sum := sha256.Sum256([]byte(voiceclean.Version + "\n" + id + "\n" + stamp))
	recording := &voiceRecording{id: id, stamp: stamp, key: fmt.Sprintf("%x", sum[:16])}
	details, ok := v.store.details(recording.key)
	if !ok {
		_, err := v.share(ctx, recording.key, true, func(ctx context.Context) ([]byte, error) {
			details, err := v.measure(ctx, recording)
			if err == nil {
				v.store.saveDetails(recording.key, details)
			}
			return nil, err
		})
		if err != nil {
			return nil, err
		}
		if details, ok = v.store.details(recording.key); !ok {
			return nil, errVoice
		}
	}
	recording.voiceDetails = details
	return recording, nil
}

// clean makes one section. It returns the audio if this call waited for it,
// and nil if it was stored already. Urgent work goes ahead of cleaning the
// rest of a recording.
func (v *voiceService) clean(ctx context.Context, recording *voiceRecording, section int, urgent bool) ([]byte, error) {
	if v.store.has(recording, section) {
		return nil, nil
	}
	return v.share(ctx, filepath.Join(recording.key, fmt.Sprint(section)), urgent, func(ctx context.Context) ([]byte, error) {
		if v.store.has(recording, section) {
			return nil, nil
		}
		audio, err := v.process(ctx, recording, section)
		if err == nil {
			// A full disk must not keep a listener from hearing it.
			v.store.save(recording, section, audio)
		}
		return audio, err
	})
}

// share runs work once for everyone who asks for the same name meanwhile, as
// soon as there is processor time for it.
func (v *voiceService) share(ctx context.Context, name string, urgent bool, work func(context.Context) ([]byte, error)) ([]byte, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	v.mu.Lock()
	if v.ctx.Err() != nil {
		v.mu.Unlock()
		return nil, errVoice
	}
	if failure, ok := v.unheard[name]; ok && urgent {
		delete(v.unheard, name)
		if time.Since(failure.at) < voiceRecent {
			v.mu.Unlock()
			return nil, voiceError(failure.err)
		}
	}
	job := v.jobs[name]
	if job == nil {
		workCtx, cancel := context.WithTimeout(v.ctx, voiceTimeout)
		job = &voiceJob{cancel: cancel, done: make(chan struct{})}
		v.jobs[name] = job
		v.wait.Go(func() {
			defer cancel()
			err := v.acquire(workCtx, urgent)
			if err == nil {
				v.mu.Lock()
				job.started = true
				v.mu.Unlock()
				job.audio, err = work(workCtx)
				<-v.slots
			}
			v.mu.Lock()
			defer v.mu.Unlock()
			// An abandoned job may already have a successor.
			if v.jobs[name] == job {
				delete(v.jobs, name)
			}
			if err != nil && job.asked && job.started && job.listeners == 0 && v.ctx.Err() == nil {
				if len(v.unheard) >= maxUnheard {
					clear(v.unheard)
				}
				v.unheard[name] = voiceFailure{err, time.Now()}
			}
			job.err = err
			close(job.done)
		})
	}
	job.waiting++
	if urgent {
		job.asked = true
		job.listeners++
	}
	v.mu.Unlock()

	select {
	case <-job.done:
		return job.audio, voiceError(job.err)
	case <-ctx.Done():
		v.mu.Lock()
		defer v.mu.Unlock()
		if urgent {
			job.listeners--
		}
		if job.waiting--; job.waiting == 0 && (!job.asked || !job.started) {
			job.cancel()
			if v.jobs[name] == job {
				delete(v.jobs, name)
			}
		}
		return nil, ctx.Err()
	}
}

// voiceError keeps the errors that say something about the track.
func voiceError(err error) error {
	if err == nil || errors.Is(err, ErrNotFound) || errors.Is(err, ErrChanged) {
		return err
	}
	return errVoice
}

// acquire waits for one of the slots. Urgent work interrupts cleaning the
// rest of a recording, which picks up again later.
func (v *voiceService) acquire(ctx context.Context, urgent bool) error {
	select {
	case v.slots <- struct{}{}:
		return nil
	default:
	}
	if urgent {
		v.pauseRest()
	}
	select {
	case v.slots <- struct{}{}:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

// openVerified opens the version of the file the recording was made from.
func (v *voiceService) openVerified(ctx context.Context, recording *voiceRecording) (Source, *os.File, error) {
	source, err := v.tracks.OpenTrack(ctx, recording.id)
	if err != nil {
		return Source{}, nil, err
	}
	if voiceStamp(source) != recording.stamp || !source.File.Unchanged() {
		_ = source.File.Close()
		return Source{}, nil, ErrChanged
	}
	input, err := transcodeInputFile(source.File)
	if err != nil {
		_ = source.File.Close()
		return Source{}, nil, err
	}
	return source, input, nil
}
