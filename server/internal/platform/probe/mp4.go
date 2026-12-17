package probe

import (
	"context"
	"math"
	"os"
	"time"

	"github.com/abema/go-mp4"
)

// MP4 is the embedded spike's in-process probe for unencrypted AAC in MP4.
// It reads movie headers and text tags without decoding audio.
type MP4 struct{}

// Check reports whether the scan can proceed without an external probe.
func (MP4) Check(ctx context.Context) error { return ctx.Err() }

// ProbeFile reads the MP4 headers and text tags from a verified open file.
func (MP4) ProbeFile(ctx context.Context, file *os.File) (Result, error) {
	tags := make(map[string]string)
	result := Result{Container: "mp4", RawTags: make(map[string][]string)}
	_, err := mp4.ReadBoxStructure(file, func(h *mp4.ReadHandle) (any, error) {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		switch h.BoxInfo.Type {
		case mp4.BoxTypeMoov(), mp4.BoxTypeTrak(), mp4.BoxTypeMdia(), mp4.BoxTypeMinf(),
			mp4.BoxTypeStbl(), mp4.BoxTypeStsd(), mp4.BoxTypeUdta(), mp4.BoxTypeMeta(), mp4.BoxTypeIlst():
			if len(h.Path) >= 7 || h.BoxInfo.Size > 32<<20 {
				return nil, ErrInvalidMedia
			}
			return h.Expand()
		case mp4.BoxTypeFtyp(), mp4.BoxTypeMvhd(), mp4.BoxTypeMp4a(), mp4.BoxTypeData():
			if h.BoxInfo.Size > 16<<10 {
				return nil, nil
			}
			box, _, err := h.ReadPayload()
			if err != nil {
				return nil, err
			}
			switch b := box.(type) {
			case *mp4.Ftyp:
				tags["major_brand"] = string(b.MajorBrand[:])
			case *mp4.Mvhd:
				if b.Timescale > 0 {
					duration := float64(b.GetDuration()) / float64(b.Timescale) * float64(time.Second)
					if duration < math.MaxInt64 {
						result.Duration = time.Duration(duration)
					}
				}
			case *mp4.AudioSampleEntry:
				result.Codec = "aac"
				result.SampleRate = int(b.SampleRate >> 16)
				result.Channels = int(b.ChannelCount)
			case *mp4.Data:
				if b.DataType == mp4.DataTypeStringUTF8 && len(h.Path) >= 2 {
					key := h.Path[len(h.Path)-2]
					name := string(key[:])
					if key[0] == 0xa9 {
						name = "©" + string(key[1:])
					}
					tags[name] = string(b.Data)
				}
			}
		default:
			if h.BoxInfo.UnderIlst && !h.BoxInfo.UnderIlstMeta && mp4.IsIlstMetaBoxType(h.BoxInfo.Type) {
				return h.Expand()
			}
		}
		return nil, nil
	})
	if ctx.Err() != nil {
		return Result{}, ctx.Err()
	}
	if err != nil || result.Codec == "" || result.Duration <= 0 || tags["major_brand"] == "" {
		return Result{}, ErrInvalidMedia
	}
	result.collectTags(tags)
	result.Tags = normalizeTags(tags, nil)
	return result, nil
}
