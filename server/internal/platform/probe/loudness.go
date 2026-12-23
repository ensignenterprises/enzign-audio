package probe

import (
	"bytes"
	"context"
	"math"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
)

// MusicGain returns attenuation in dB. Untagged songs require an integrated EBU R128 reading.
func (p Prober) MusicGain(ctx context.Context, file *os.File, result Result) *float64 {
	if level := taggedGain(result); level != nil {
		return level
	}
	if p.FFmpeg == "" {
		return nil
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Minute)
	defer cancel()
	input := audioproc.DescriptorPath()
	args := []string{"-hide_banner", "-nostats", "-nostdin", "-xerror", "-threads", "1",
		"-format_whitelist", audioproc.StandaloneFormats}
	if input == "" {
		if _, err := file.Seek(0, 0); err != nil {
			return nil
		}
		args = append(args, "-protocol_whitelist", "fd", "-fd", "0", "-i", "fd:")
	} else {
		args = append(args, "-protocol_whitelist", "file", "-i", input)
	}
	args = append(args, "-map", "0:"+strconv.Itoa(result.AudioStream), "-map_metadata", "-1", "-map_chapters", "-1",
		"-filter_threads", "1", "-af", "ebur128=framelog=verbose", "-f", "null", "-")
	cmd := audioproc.Command(ctx, p.FFmpeg, args...)
	if input == "" {
		cmd.Stdin = file
	} else {
		cmd.ExtraFiles = []*os.File{file}
	}
	var tail summaryTail
	cmd.Stderr = &tail
	if cmd.Run() != nil {
		return nil
	}
	return tail.gain()
}

// taggedGain reads the ReplayGain track tag, or returns nil without one.
func taggedGain(result Result) *float64 {
	tags := normalizedKeys(firstTags(result.RawTags))
	value := strings.TrimSpace(strings.TrimSuffix(strings.ToLower(tags["replaygaintrackgain"]), "db"))
	gain, err := strconv.ParseFloat(strings.Replace(value, ",", ".", 1), 64)
	if err != nil {
		return nil
	}
	return attenuation(gain)
}

func firstTags(raw map[string][]string) map[string]string {
	tags := map[string]string{}
	for key, values := range raw {
		if len(values) > 0 {
			tags[key] = values[0]
		}
	}
	return tags
}

func attenuation(db float64) *float64 {
	if math.IsNaN(db) || math.IsInf(db, 0) {
		return nil
	}
	gain := max(-24.0, min(0.0, db))
	return &gain
}

// Keep just the final diagnostic block. Never emit FFmpeg text in logs or errors.
type summaryTail []byte

func (s *summaryTail) Write(data []byte) (int, error) {
	const limit = 4096
	n := len(data)
	if n > limit {
		data = data[n-limit:]
	}
	if extra := len(*s) + len(data) - limit; extra > 0 {
		*s = (*s)[extra:]
	}
	*s = append(*s, data...)
	return n, nil
}

func (s summaryTail) gain() *float64 {
	const marker = "Integrated loudness:"
	at := bytes.LastIndex(s, []byte(marker))
	if at < 0 {
		return nil
	}
	fields := strings.Fields(string(s[at+len(marker):]))
	if len(fields) < 3 || fields[0] != "I:" || fields[2] != "LUFS" {
		return nil
	}
	lufs, err := strconv.ParseFloat(fields[1], 64)
	if err != nil || lufs <= -70 {
		return nil
	}
	return attenuation(-18 - lufs)
}
