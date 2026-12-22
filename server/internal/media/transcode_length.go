package media

import (
	"bytes"
	"strconv"
	"time"
)

// transcodeLength follows FFmpeg's -progress report to learn how much audio
// it wrote. FFmpeg decodes past damage, so it also succeeds on a ruined file
// after writing only a moment of sound, which a player would take for the
// whole track and skip.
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

// ruined reports whether a finished transcode holds under a tenth of the
// track. A file that was cut short still plays as far as it goes.
func (l *transcodeLength) ruined(track time.Duration) bool {
	return l.ended && l.written < track/10
}
