package media

import (
	"bytes"
	"context"
	"errors"
	"io"
	"strconv"
	"time"
)

// transcodeLength follows FFmpeg's -progress report to learn how much audio
// it wrote. FFmpeg decodes past damage, so it also succeeds when it could not
// read or decode most of a file, and a player would take what it wrote for the
// whole track.
type transcodeLength struct {
	line    []byte
	written time.Duration
	ended   bool
}

func (l *transcodeLength) Write(p []byte) (int, error) {
	n := len(p)
	for len(p) > 0 {
		part, rest, whole := bytes.Cut(p, []byte("\n"))
		// Progress lines are short. Drop the rest of any longer line.
		l.line = append(l.line, part[:min(len(part), 64-len(l.line))]...)
		if !whole {
			break
		}
		if value, ok := bytes.CutPrefix(l.line, []byte("out_time_us=")); ok {
			if us, err := strconv.ParseInt(string(value), 10, 64); err == nil {
				l.written = time.Duration(us) * time.Microsecond
			}
		} else if string(l.line) == "progress=end" {
			l.ended = true
		}
		l.line, p = l.line[:0], rest
	}
	return n, nil
}

// full reports whether a finished transcode is as long as the catalog says.
// Only such a transcode is worth keeping for later requests.
func (l *transcodeLength) full(track time.Duration) bool {
	return !l.ended || (track > 0 && l.written >= track-time.Second)
}

// whole reports whether a finished transcode holds all the audio in its file.
// The cataloged length can be a poor estimate and a file can be cut short, so
// a shorter transcode counts when the file can be read to its end, unless it
// is only a moment long. Reading can take a while, so it calls progress.
func (l *transcodeLength) whole(ctx context.Context, source Source, progress func()) bool {
	if l.full(source.Duration) {
		return true
	}
	if l.written < 2*time.Second && l.written < source.Duration/10 {
		return false
	}
	return readable(ctx, source.File, progress)
}

// readable reads a file to its end, because FFmpeg treats a read error as the
// end of its input.
func readable(ctx context.Context, file io.ReadSeeker, progress func()) bool {
	if _, err := file.Seek(0, io.SeekStart); err != nil {
		return false
	}
	buf := make([]byte, 1<<20)
	for ctx.Err() == nil {
		if _, err := file.Read(buf); err != nil {
			return errors.Is(err, io.EOF)
		}
		progress()
	}
	return false
}
