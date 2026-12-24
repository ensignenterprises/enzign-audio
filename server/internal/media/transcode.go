package media

import (
	"context"
	"errors"
	"net/http"
	"os"
	"os/exec"
	"strconv"
	"sync/atomic"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
)

func (s *Service) transcode(w http.ResponseWriter, r *http.Request, source Source, key cacheKey) error {
	if !r.ProtoAtLeast(1, 1) {
		return errNeedsHTTP11
	}
	binary, err := exec.LookPath(s.ffmpeg)
	if err != nil {
		return errFFmpegMissing
	}
	if r.Method == http.MethodHead {
		w.Header().Set("Content-Type", transcodeType)
		w.Header().Set("Accept-Ranges", "none")
		w.WriteHeader(http.StatusOK)
		return nil
	}
	if !s.acquireLive(r.Context()) {
		return errBusy
	}
	defer func() { <-s.slots }()

	descriptor := audioproc.DescriptorPath()
	if !source.File.Unchanged() {
		return ErrChanged
	}
	input, err := transcodeInputFile(source.File)
	if err != nil {
		return err
	}

	ctx, cancel := context.WithCancelCause(r.Context())
	defer cancel(nil)
	watchDone := make(chan struct{})
	go func() {
		defer close(watchDone)
		watchTranscodeInput(ctx, source.File, cancel)
	}()
	copyOut := s.cache.capture(key)
	defer copyOut.finish(false)
	output := &transcodeOutput{copyOut: copyOut, stream: httpx.NewStreamWriter(w, s.writeTimeout), source: source.File, ctx: ctx, cancel: cancel}
	output.touch()
	// Cancel FFmpeg if it stops producing output or the client stalls.
	go watchTranscodeProgress(ctx, output, s.writeTimeout, cancel)
	cmd := transcodeCommand(ctx, binary, input, source, descriptor)
	cmd.Stdout = output
	var length transcodeLength
	cmd.Stderr = &length
	err = cmd.Run()
	if err == nil {
		err = ctx.Err()
	}
	if err == nil && !length.whole(ctx, source, output.touch) {
		err = errTranscode
	}
	cancel(nil)
	<-watchDone
	changed := errors.Is(context.Cause(ctx), ErrChanged) || !source.File.Unchanged()
	if err != nil || !output.started || changed {
		if output.started {
			// A partial transcode must end as a broken stream so the player
			// can tell it did not receive the whole track.
			panic(http.ErrAbortHandler)
		}
		if changed {
			return ErrChanged
		}
		return errTranscode
	}
	copyOut.finish(length.full(source.Duration))
	return nil
}

func transcodeCommand(ctx context.Context, binary string, file *os.File, source Source, descriptor string) *exec.Cmd {
	rate := "192k"
	if lossless(source) {
		rate = highRate
	}
	return decodeCommand(ctx, binary, file, source.AudioStream, descriptor, nil, []string{
		"-c:a", "aac", "-profile:a", "aac_low", "-ac", "2", "-b:a", rate, "-threads:a", "1",
		"-f", "mp4", "-movflags", "+empty_moov+default_base_moof",
		"-frag_duration", "500000", "-flush_packets", "1", "-progress", "pipe:2", "pipe:1",
	})
}

// decodeCommand restricts both playback and analysis to the selected stream
// of the verified, inherited file. Neither operation reopens a library path.
// FFmpeg decodes past damage, as players do. With -xerror one bad packet would
// cut a song off there.
func decodeCommand(ctx context.Context, binary string, file *os.File, audioStream int, descriptor string, seek, output []string) *exec.Cmd {
	input := []string{"-protocol_whitelist", "file", "-i", descriptor}
	if descriptor == "" {
		// FFmpeg's fd protocol reads the inherited file, with seeking. A
		// catalog path would let a replacement race redirect the transcode.
		input = []string{"-protocol_whitelist", "fd", "-fd", "0", "-i", "fd:"}
	}
	args := []string{
		"-hide_banner", "-loglevel", "quiet", "-nostats", "-nostdin",
		"-format_whitelist", audioproc.StandaloneFormats, "-threads", "1",
	}
	args = append(args, seek...)
	args = append(args, input...)
	args = append(args,
		"-map", "0:"+strconv.Itoa(audioStream), "-map_metadata", "-1", "-map_chapters", "-1",
	)
	args = append(args, output...)
	cmd := audioproc.Command(ctx, binary, args...)
	if descriptor == "" {
		cmd.Stdin = file
	} else {
		cmd.ExtraFiles = append(cmd.ExtraFiles, file)
	}
	return cmd
}

// transcodeOutput waits for FFmpeg to produce bytes before committing 200
// and flushes each write. HTTP/1.1 uses chunking and HTTP/2 uses data frames.
type transcodeOutput struct {
	copyOut  *liveCopy
	stream   httpx.StreamWriter
	source   VerifiedFile
	ctx      context.Context
	cancel   context.CancelCauseFunc
	started  bool
	progress atomic.Int64 // UnixNano of the last write, or later read, that completed
}

const errStalled Error = "transcode output stalled"

func watchTranscodeProgress(ctx context.Context, o *transcodeOutput, timeout time.Duration, cancel context.CancelCauseFunc) {
	ticker := time.NewTicker(timeout / 4)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			if time.Since(time.Unix(0, o.progress.Load())) > timeout {
				cancel(errStalled)
				return
			}
		}
	}
}

// touch records progress, so watchTranscodeProgress does not cancel.
func (o *transcodeOutput) touch() { o.progress.Store(time.Now().UnixNano()) }

func (o *transcodeOutput) Write(p []byte) (int, error) {
	if err := o.ctx.Err(); err != nil {
		return 0, err
	}
	if !o.source.Unchanged() {
		o.cancel(ErrChanged)
		return 0, ErrChanged
	}
	if !o.started {
		o.stream.Header().Set("Content-Type", transcodeType)
		o.stream.Header().Set("Accept-Ranges", "none")
		o.started = true
	}
	n, err := o.stream.WriteContext(o.ctx, p, true)
	if err == nil {
		o.copyOut.offer(p[:n])
		o.touch()
	}
	if err != nil {
		o.cancel(err)
	}
	return n, err
}
