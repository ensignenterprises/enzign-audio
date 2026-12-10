package media

import (
	"context"
	"io"
	"os"
	"time"
)

// FFmpeg needs seekable input. Give it a private copy made through verified
// reads so the child can never read from a file being edited in place.
func stageTranscodeInput(ctx context.Context, source VerifiedFile, descriptor string) (*os.File, func(), error) {
	file, err := os.CreateTemp("", "enzign-audio-transcode-*")
	if err != nil {
		return nil, nil, errTranscode
	}
	path := file.Name()
	if descriptor != "" && os.Remove(path) == nil {
		path = ""
	}
	discard := func() {
		_ = file.Close()
		if path != "" {
			_ = os.Remove(path)
		}
	}

	_, err = io.Copy(file, transcodeInput{ctx, source})
	if !source.Unchanged() {
		discard()
		return nil, nil, ErrChanged
	}
	if err == nil {
		_, err = file.Seek(0, io.SeekStart)
	}
	if err != nil {
		discard()
		return nil, nil, errTranscode
	}
	return file, discard, nil
}

type transcodeInput struct {
	ctx    context.Context
	source io.Reader
}

func (r transcodeInput) Read(p []byte) (int, error) {
	if err := r.ctx.Err(); err != nil {
		return 0, err
	}
	return r.source.Read(p)
}

func watchTranscodeInput(ctx context.Context, source VerifiedFile, cancel context.CancelCauseFunc) {
	ticker := time.NewTicker(250 * time.Millisecond)
	defer ticker.Stop()
	for {
		if !source.Unchanged() {
			cancel(ErrChanged)
			return
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}
