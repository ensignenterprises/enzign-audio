package probe

import (
	"encoding/json"
	"errors"
	"time"
)

type probeJSON struct {
	Format struct {
		Name     string            `json:"format_name"`
		Duration string            `json:"duration"`
		Bitrate  string            `json:"bit_rate"`
		Tags     map[string]string `json:"tags"`
	} `json:"format"`
	Streams  []streamJSON `json:"streams"`
	Chapters []struct {
		Start string            `json:"start_time"`
		End   string            `json:"end_time"`
		Tags  map[string]string `json:"tags"`
	} `json:"chapters"`
}

type streamJSON struct {
	Index       int               `json:"index"`
	Type        string            `json:"codec_type"`
	Codec       string            `json:"codec_name"`
	Duration    string            `json:"duration"`
	Bitrate     string            `json:"bit_rate"`
	SampleRate  string            `json:"sample_rate"`
	Channels    int               `json:"channels"`
	Tags        map[string]string `json:"tags"`
	Disposition struct {
		Default     int `json:"default"`
		AttachedPic int `json:"attached_pic"`
	} `json:"disposition"`
}

func parse(data []byte) (Result, error) {
	var input probeJSON
	if err := json.Unmarshal(data, &input); err != nil {
		return Result{}, errors.New("decode ffprobe metadata")
	}
	result := Result{
		Container: input.Format.Name,
		RawTags:   make(map[string][]string),
	}
	result.collectTags(input.Format.Tags)
	audio := primaryAudio(input.Streams)
	for i := range input.Streams {
		stream := &input.Streams[i]
		result.HasCover = result.HasCover || stream.Disposition.AttachedPic == 1
		result.collectTags(stream.Tags)
	}
	if audio == nil || result.Container == "" {
		return Result{}, ErrInvalidMedia
	}

	result.Codec = audio.Codec
	result.AudioStream = audio.Index
	result.Duration = seconds(input.Format.Duration)
	if result.Duration <= 0 {
		result.Duration = max(0, seconds(audio.Duration))
	}
	result.Bitrate = positiveInt(audio.Bitrate, 64)
	if result.Bitrate == 0 {
		result.Bitrate = positiveInt(input.Format.Bitrate, 64)
	}
	result.SampleRate = int(positiveInt(audio.SampleRate, 32))
	result.Channels = audio.Channels
	result.Tags = normalizeTags(input.Format.Tags, audio.Tags)
	for _, chapter := range input.Chapters {
		result.Chapters = append(result.Chapters, Chapter{
			Start:   seconds(chapter.Start),
			End:     seconds(chapter.End),
			Title:   normalizedKeys(chapter.Tags)["title"],
			RawTags: chapter.Tags,
		})
	}
	return result, nil
}

func (r *Result) collectTags(tags map[string]string) {
	for key, value := range tags {
		r.RawTags[key] = append(r.RawTags[key], value)
	}
}

func seconds(value string) time.Duration {
	duration, _ := time.ParseDuration(value + "s")
	return duration
}

// primaryAudio is the first audio stream marked default, or else the first
// audio stream.
func primaryAudio(streams []streamJSON) *streamJSON {
	var first *streamJSON
	for i := range streams {
		s := &streams[i]
		if s.Type != "audio" {
			continue
		}
		if s.Disposition.Default == 1 {
			return s
		}
		if first == nil {
			first = s
		}
	}
	return first
}
