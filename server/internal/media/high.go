package media

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/filecache"
)

const highQuality = "high"

// highRate is transparent for nearly everyone, at about a quarter of a CD.
const highRate = "256k"

// highWaiting is enough for two people who each play a queue.
const highWaiting = 4

// highCopies keeps finished AAC copies of lossless tracks across restarts. A
// player gets one only once it is whole, so it seeks as in the original.
type highCopies struct {
	files *filecache.Cache
	ctx   context.Context
	stop  context.CancelFunc

	mu      sync.Mutex
	running bool
	waiting []string // the last tracks asked for while another was being made
	idle    sync.WaitGroup
}

// ConfigureHighQuality keeps up to limit bytes of copies in dir. Call once before serving.
func (s *Service) ConfigureHighQuality(parent context.Context, dir string, limit int64) error {
	if limit <= 0 || dir == "" {
		return nil
	}
	files, err := filecache.Open(dir, limit)
	if err != nil {
		return err
	}
	ctx, stop := context.WithCancel(parent)
	s.high = &highCopies{files: files, ctx: ctx, stop: stop}
	return nil
}

func (h *highCopies) close(ctx context.Context) error {
	if h == nil {
		return nil
	}
	h.stop()
	done := make(chan struct{})
	go func() { defer close(done); h.idle.Wait() }()
	select {
	case <-done:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

// lossless reports a codec that keeps every sample, at a size worth reducing.
func lossless(source Source) bool {
	switch source.Codec {
	case "flac", "alac", "ape", "wavpack", "tta", "wmalossless":
	default:
		if !strings.HasPrefix(source.Codec, "pcm_") {
			return false
		}
	}
	const worthwhile = 400_000 // bits per second
	return source.Duration > 0 && float64(source.Size*8)/source.Duration.Seconds() > worthwhile
}

// highKey names the copy of one version of a file. Change the number when
// copies are made differently.
func highKey(id string, source Source) string {
	return fmt.Sprintf("high-%x", sha256.Sum256(fmt.Appendf(nil, "1:%s:%s:%d", id, source.Stamp, source.AudioStream)))[:37]
}

func continuesHigh(r *http.Request) bool {
	return r.Method == http.MethodGet && r.Header.Get("Range") != "" && strings.Contains(r.Header.Get("If-Range"), `"high-`)
}

// serveHigh sends the prepared copy, or returns false for the caller to send
// what it would send otherwise.
func (s *Service) serveHigh(w http.ResponseWriter, r *http.Request, id string, source Source) (bool, error) {
	if s.high == nil || !lossless(source) {
		return false, nil
	}
	key := highKey(id, source)
	known := strings.Join(r.Header.Values("If-None-Match"), ",")
	for tag := range strings.SplitSeq(known, ",") {
		// The client's copy is of this version, even if the server no longer has its own.
		if tag = strings.TrimSpace(tag); strings.HasPrefix(tag, `"`+key) {
			w.Header().Set("Cache-Control", "private, no-cache")
			w.Header().Set("ETag", tag)
			w.WriteHeader(http.StatusNotModified)
			return true, nil
		}
	}
	// A player that started with the original has to finish it.
	original := entityTag(id, source)
	if strings.Contains(known, original) || strings.Contains(r.Header.Get("If-Range"), original) {
		return false, nil
	}
	name, ok := s.high.files.Find(key)
	if !ok {
		return false, nil
	}
	file, ok := s.high.files.OpenFile(name)
	if !ok {
		return false, nil
	}
	defer func() { _ = file.Close() }()
	info, err := file.Stat()
	if err != nil {
		return false, nil //nolint:nilerr // The original is as good.
	}
	return true, s.serveOriginal(w, r, id, transcodeType, Source{
		File: highFile{file, source.File}, Size: info.Size(), Tag: `"` + name + `"`, Modified: source.Modified,
	})
}

// highFile is a copy that is only good while its original stays the same.
type highFile struct {
	*os.File
	original VerifiedFile
}

func (f highFile) Unchanged() bool { return f.original.Unchanged() }

// prepareHigh makes a copy in the background, one at a time. A player that
// skips ahead only needs the last tracks it asked for.
func (s *Service) prepareHigh(id string) {
	h := s.high
	if h == nil {
		s.prewarm(id)
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.ctx.Err() != nil {
		return
	}
	if h.running {
		h.waiting = append(slices.DeleteFunc(h.waiting, func(other string) bool { return other == id }), id)
		h.waiting = h.waiting[max(0, len(h.waiting)-highWaiting):]
		return
	}
	h.running = true
	h.idle.Go(func() {
		for more := true; more; {
			// Failing only means that players get the original.
			_ = s.makeHigh(id)
			h.mu.Lock()
			more = len(h.waiting) > 0 && h.ctx.Err() == nil
			if more {
				id, h.waiting = h.waiting[0], h.waiting[1:]
			}
			h.running = more
			h.mu.Unlock()
		}
	})
}

func (s *Service) makeHigh(id string) error {
	ctx, cancel := context.WithTimeout(s.high.ctx, time.Hour)
	defer cancel()
	source, err := s.tracks.OpenTrack(ctx, id)
	if err != nil {
		return err
	}
	defer func() { _ = source.File.Close() }()
	key := highKey(id, source)
	if _, made := s.high.files.Find(key); made {
		return nil
	}
	size := highSize(source.Duration)
	if !lossless(source) || !s.high.files.MakeRoom(size) {
		// A phone may still need it converted.
		s.prewarmInTurn(ctx, id)
		return nil
	}
	input, err := transcodeInputFile(source.File)
	if err != nil {
		return err
	}
	path, err := s.high.files.Unfinished()
	if err != nil {
		return err
	}
	defer func() { _ = os.Remove(path) }()

	run, stop := context.WithCancelCause(ctx)
	watched := make(chan struct{})
	go func() { defer close(watched); watchTranscodeInput(run, source.File, stop) }()
	cmd := highCommand(run, s.ffmpeg, input, source.AudioStream, audioproc.DescriptorPath(), path, size)
	var length transcodeLength
	cmd.Stderr = &length
	if err = cmd.Start(); err == nil {
		// Whoever listens now comes first.
		audioproc.LowerPriority(cmd)
		err = cmd.Wait()
	}
	stop(nil)
	<-watched
	if err != nil {
		return err
	}
	if !source.File.Unchanged() || !length.full(source.Duration) {
		return errTranscode
	}
	digest, err := fileDigest(path)
	if err != nil {
		return err
	}
	return s.high.files.Adopt(key+"-"+digest, path)
}

// highSize is more than a copy of this length needs, with its index.
func highSize(length time.Duration) int64 {
	const bytesPerSecond = 32_000
	return int64(length.Seconds()*bytesPerSecond*1.1) + 64<<10
}

// highCommand writes an ordinary MP4 with its index first. Sample rates that
// need no more than CD quality to sound the same are kept, higher ones aren't.
func highCommand(ctx context.Context, binary string, file *os.File, audioStream int, descriptor, output string, limit int64) *exec.Cmd {
	return decodeCommand(ctx, binary, file, audioStream, descriptor, nil, []string{
		"-af", "aformat=sample_rates=48000|44100|32000|24000|22050|16000",
		"-c:a", "aac", "-profile:a", "aac_low", "-ac", "2", "-b:a", highRate, "-threads:a", "1",
		"-f", "mp4", "-movflags", "+faststart", "-progress", "pipe:2", "-fs", strconv.FormatInt(limit, 10), "-y", output,
	})
}

func fileDigest(path string) (string, error) {
	file, err := os.Open(path) // #nosec G304 -- a new file in the server's own folder.
	if err != nil {
		return "", err
	}
	sum := sha256.New()
	_, err = io.Copy(sum, file)
	return fmt.Sprintf("%x", sum.Sum(nil))[:16], errors.Join(err, file.Close())
}
