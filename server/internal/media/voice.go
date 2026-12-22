package media

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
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
	rest *voiceRest
	wait sync.WaitGroup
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
	cancel          context.CancelFunc
	waiting         int
	urgent, started bool
	done            chan struct{}
	err             error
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
		// Two sections at a time keep up on slow processors, and leave
		// room for everything else on small ones.
		slots: make(chan struct{}, min(2, max(1, runtime.NumCPU()/2))),
		ctx:   ctx, cancel: cancel, jobs: make(map[string]*voiceJob),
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
		v.cleanRest(recording, first, true)
		for section := first; section <= last && err == nil; section++ {
			err = v.clean(brief, recording, section, true)
		}
	}
	if err != nil && brief.Err() != nil && ctx.Err() == nil {
		return false, nil
	}
	return err == nil, err
}

func voiceStamp(source Source) string {
	return fmt.Sprintf("%s:%d", source.Stamp, source.AudioStream)
}

// open returns a recording's details, working them out the first time.
func (v *voiceService) open(ctx context.Context, id, stamp string) (*voiceRecording, error) {
	sum := sha256.Sum256([]byte(voiceclean.Version + "\n" + id + "\n" + stamp))
	recording := &voiceRecording{id: id, stamp: stamp, key: fmt.Sprintf("%x", sum[:16])}
	// Details are stored and read back, and could be evicted in between.
	for range 3 {
		if details, ok := v.store.details(recording.key); ok {
			recording.voiceDetails = details
			return recording, nil
		}
		err := v.share(ctx, recording.key, true, func(ctx context.Context) error {
			details, err := v.measure(ctx, recording)
			if err != nil {
				return err
			}
			return v.store.saveDetails(recording.key, details)
		})
		if err != nil {
			return nil, err
		}
	}
	return nil, errVoice
}

// clean makes sure one section is stored. Urgent work goes ahead of cleaning
// the rest of a recording.
func (v *voiceService) clean(ctx context.Context, recording *voiceRecording, section int, urgent bool) error {
	if v.store.has(recording, section) {
		return nil
	}
	return v.share(ctx, filepath.Join(recording.key, fmt.Sprint(section)), urgent, func(ctx context.Context) error {
		if v.store.has(recording, section) {
			return nil
		}
		audio, err := v.process(ctx, recording, section)
		if err != nil {
			return err
		}
		return v.store.save(recording, section, audio)
	})
}

// share runs work once for everyone who asks for the same name meanwhile, as
// soon as there is processor time for it.
func (v *voiceService) share(ctx context.Context, name string, urgent bool, work func(context.Context) error) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	v.mu.Lock()
	if v.ctx.Err() != nil {
		v.mu.Unlock()
		return errVoice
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
				err = work(workCtx)
				<-v.slots
			}
			v.mu.Lock()
			defer v.mu.Unlock()
			// An abandoned job may already have a successor.
			if v.jobs[name] == job {
				delete(v.jobs, name)
			}
			job.err = err
			close(job.done)
		})
	}
	job.waiting++
	job.urgent = job.urgent || urgent
	v.mu.Unlock()

	select {
	case <-job.done:
		if job.err != nil && !errors.Is(job.err, ErrNotFound) && !errors.Is(job.err, ErrChanged) {
			return errVoice
		}
		return job.err
	case <-ctx.Done():
		v.mu.Lock()
		defer v.mu.Unlock()
		if job.waiting--; job.waiting == 0 && (!job.urgent || !job.started) {
			job.cancel()
			if v.jobs[name] == job {
				delete(v.jobs, name)
			}
		}
		return ctx.Err()
	}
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
