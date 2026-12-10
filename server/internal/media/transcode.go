package media

import (
	"context"
	"net/http"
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

	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	cmd := transcodeCommand(ctx, binary, source, audioproc.DescriptorPath())
	output := &transcodeOutput{writer: w, cancel: cancel}
	cmd.Stdout = output
	if err := cmd.Run(); err != nil || !output.started {
		if output.started {
			// A partial transcode must end as a broken stream so the player
			// can tell it did not receive the whole track.
			panic(http.ErrAbortHandler)
		}
		return errTranscode
	}
	return nil
}

func transcodeCommand(ctx context.Context, binary string, source Source, descriptor string) *exec.Cmd {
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
		"-map", "0:"+strconv.Itoa(source.AudioStream), "-map_metadata", "-1", "-map_chapters", "-1",
		"-c:a", "aac", "-profile:a", "aac_low", "-ac", "2", "-b:a", "128k", "-threads:a", "1",
		"-f", "mp4", "-movflags", "+empty_moov+default_base_moof",
		"-frag_duration", "500000", "-flush_packets", "1", "pipe:1",
	)
	cmd := audioproc.Command(ctx, binary, args...)
	if descriptor == "" {
		cmd.Stdin = source.File
	} else {
		cmd.ExtraFiles = append(cmd.ExtraFiles, source.File)
	}
	return cmd
}

// transcodeOutput waits for FFmpeg to produce bytes before committing 200
// and flushes each write. HTTP/1.1 uses chunking and HTTP/2 uses data frames.
type transcodeOutput struct {
	writer  http.ResponseWriter
	cancel  context.CancelFunc
	started bool
}

func (o *transcodeOutput) Write(p []byte) (int, error) {
	if !o.started {
		o.writer.Header().Set("Content-Type", transcodeType)
		o.writer.Header().Set("Accept-Ranges", "none")
		o.started = true
	}
	n, err := o.writer.Write(p)
	if err == nil {
		err = http.NewResponseController(o.writer).Flush()
	}
	if err != nil {
		o.cancel()
	}
	return n, err
}
