package media

import (
	"context"
	"io"
	"os"
	"time"
)

// openFile exposes the verified handle so FFmpeg can read it directly: a
// copy would delay playback and need temporary space the size of the
// source. In-place edits are caught by watchTranscodeInput and by every
// output write, which kill FFmpeg and abort the response, so a player never
// receives a complete track built from changed bytes.
type openFile interface {
	OSFile() *os.File
}

func transcodeInputFile(source VerifiedFile) (*os.File, error) {
	f, ok := source.(openFile)
	if !ok {
		return nil, errTranscode
	}
	file := f.OSFile()
	// macOS's /dev/fd and Windows' inherited handle share this offset.
	if _, err := file.Seek(0, io.SeekStart); err != nil {
		return nil, errTranscode
	}
	return file, nil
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
