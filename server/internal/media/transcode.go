package media

import (
	"context"
	"errors"
	"net/http"
	"os"
	"os/exec"
	"strconv"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
)

func (s *Service) transcode(w http.ResponseWriter, r *http.Request, source Source) error {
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
	select {
	case s.slots <- struct{}{}:
		defer func() { <-s.slots }()
	default:
		return errBusy
	}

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
	cmd := transcodeCommand(ctx, binary, input, source.AudioStream, descriptor)
	output := &transcodeOutput{stream: newStreamWriter(w, s.writeTimeout), source: source.File, cancel: cancel}
	cmd.Stdout = output
	err = cmd.Run()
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
	return nil
}

func transcodeCommand(ctx context.Context, binary string, file *os.File, audioStream int, descriptor string) *exec.Cmd {
	input := []string{"-protocol_whitelist", "file", "-i", descriptor}
	if descriptor == "" {
		// FFmpeg's fd protocol reads the inherited file, with seeking. A
		// catalog path would let a replacement race redirect the transcode.
		input = []string{"-protocol_whitelist", "fd", "-fd", "0", "-i", "fd:"}
	}
	args := []string{
		"-hide_banner", "-loglevel", "error", "-nostdin", "-xerror",
		"-format_whitelist", audioproc.StandaloneFormats, "-threads", "1",
	}
	args = append(args, input...)
	args = append(args,
		"-map", "0:"+strconv.Itoa(audioStream), "-map_metadata", "-1", "-map_chapters", "-1",
		"-c:a", "aac", "-profile:a", "aac_low", "-ac", "2", "-b:a", "128k", "-threads:a", "1",
		"-f", "mp4", "-movflags", "+empty_moov+default_base_moof",
		"-frag_duration", "500000", "-flush_packets", "1", "pipe:1",
	)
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
	stream  streamWriter
	source  VerifiedFile
	cancel  context.CancelCauseFunc
	started bool
}

func (o *transcodeOutput) Write(p []byte) (int, error) {
	if !o.source.Unchanged() {
		o.cancel(ErrChanged)
		return 0, ErrChanged
	}
	if !o.started {
		o.stream.writer.Header().Set("Content-Type", transcodeType)
		o.stream.writer.Header().Set("Accept-Ranges", "none")
		o.started = true
	}
	n, err := o.stream.Write(p)
	if err == nil {
		err = o.stream.controller.Flush()
	}
	if err != nil {
		o.cancel(err)
	}
	return n, err
}
