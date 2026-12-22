package media

import (
	"context"
	"io"
	"os"
	"os/exec"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
)

// Only one speculative encode may run, leaving capacity for live playback.
func (s *Service) prewarm(id string) {
	c := s.cache
	if c == nil {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.job != nil || c.ctx.Err() != nil {
		return
	}
	if len(s.slots) == cap(s.slots) {
		return
	}
	c.job = make(chan struct{})
	ctx, cancel := context.WithTimeout(c.ctx, 2*time.Hour)
	c.interrupt = cancel
	go func() {
		defer func() {
			c.mu.Lock()
			close(c.job)
			c.job = nil
			c.interrupt = nil
			c.mu.Unlock()
		}()

		defer cancel()
		source, err := s.tracks.OpenTrack(ctx, id)
		if err != nil {
			return
		}
		defer func() { _ = source.File.Close() }()
		out := c.begin(keyFor(id, source))
		if out == nil {
			return
		}
		defer out.finish(false)
		input, err := transcodeInputFile(source.File)
		if err != nil || !source.File.Unchanged() {
			return
		}
		run, stop := context.WithCancelCause(ctx)
		done := make(chan struct{})
		go func() { defer close(done); watchTranscodeInput(run, source.File, stop) }()
		cmd := transcodeCommand(run, s.ffmpeg, input, source.AudioStream, audioproc.DescriptorPath())
		var length transcodeLength
		cmd.Stderr = &length
		err = s.runPreparation(cmd, out)
		whole := err == nil && length.whole(run, source)
		stop(nil)
		<-done
		out.finish(whole && ctx.Err() == nil && source.File.Unchanged())
	}()
}

// Give the child its own pipe so Cmd.Wait never waits on the cache disk.
// The worker retains its file and job until the copy drains, but releases
// encoder capacity as soon as the child exits.
func (s *Service) runPreparation(cmd *exec.Cmd, out io.Writer) error {
	reader, writer, err := os.Pipe()
	if err != nil {
		return err
	}
	defer func() { _ = reader.Close() }()
	select {
	case s.slots <- struct{}{}:
	default:
		_ = writer.Close()
		return errBusy
	}
	cmd.Stdout = writer
	err = cmd.Start()
	_ = writer.Close()
	if err != nil {
		<-s.slots
		return err
	}
	copied := make(chan error, 1)
	go func() {
		_, err := io.Copy(out, reader)
		_ = reader.Close()
		copied <- err
	}()
	err = cmd.Wait()
	<-s.slots
	copyErr := <-copied
	if err != nil {
		return err
	}
	return copyErr
}

// Reclaim the speculative slot before rejecting a live player. Waiting is
// bounded even if the filesystem stalls or FFmpeg cannot exit immediately.
func (s *Service) acquireLive(ctx context.Context) bool {
	select {
	case s.slots <- struct{}{}:
		return true
	default:
	}
	c := s.cache
	if c == nil {
		return false
	}
	c.mu.Lock()
	active := c.interrupt != nil
	if active {
		c.interrupt()
	}
	c.mu.Unlock()
	if !active {
		select {
		case s.slots <- struct{}{}:
			return true
		default:
			return false
		}
	}
	timer := time.NewTimer(2 * time.Second)
	defer timer.Stop()
	select {
	case s.slots <- struct{}{}:
		return true
	case <-ctx.Done():
		return false
	case <-timer.C:
		return false
	}
}
