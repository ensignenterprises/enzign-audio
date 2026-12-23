package probe

import (
	"context"
	"os"
)

// MusicGain reads a ReplayGain tag. Measuring an untagged song needs FFmpeg,
// so inside the apps it plays at its own level.
func (Native) MusicGain(_ context.Context, _ *os.File, result Result) *float64 {
	return taggedGain(result)
}
