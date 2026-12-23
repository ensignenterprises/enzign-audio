package probe

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"time"
)

// ErrUnsupported means the file is audio this device cannot play. It is also
// an ErrInvalidMedia, so scans skip the file.
var ErrUnsupported = fmt.Errorf("%w: the device cannot play it", ErrInvalidMedia)

// Native reads metadata in-process, for the library engine inside the apps,
// where FFprobe can't run (ADR 0020). It reads headers and tags of MP3, AAC,
// MP4, FLAC, Ogg, WAV and AIFF files without decoding audio, and names
// containers and codecs as FFprobe does.
type Native struct {
	// Plays reports whether the device can play a probed file. Nil accepts all.
	Plays func(Result) bool
}

// Check reports whether a scan can proceed. There is no external tool to miss.
func (Native) Check(ctx context.Context) error { return ctx.Err() }

// ProbeFile reads metadata from an open regular file. The caller owns f.
func (n Native) ProbeFile(ctx context.Context, f *os.File) (Result, error) {
	audio, err := openNative(ctx, f)
	if err != nil {
		return Result{}, err
	}
	if n.Plays != nil && !n.Plays(audio.Result) {
		return Result{}, ErrUnsupported
	}
	return audio.Result, nil
}

// Cover returns the embedded cover picture's bytes, or nil without one.
func (Native) Cover(ctx context.Context, f *os.File) []byte {
	audio, err := openNative(ctx, f)
	if err != nil {
		return nil
	}
	return audio.cover
}

// nativeAudio is one parsed file. The parsers fill Result and cover.
type nativeAudio struct {
	Result
	cover []byte
	tags  map[string]string
	id3   []*io.SectionReader // Leading ID3v2 tags, in file order.
}

func openNative(ctx context.Context, f *os.File) (audio *nativeAudio, err error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	info, err := f.Stat()
	if err != nil {
		return nil, pathError("stat audio input", err)
	}
	if !info.Mode().IsRegular() {
		return nil, ErrInvalidMedia
	}
	// A malformed file must never take the app down with it.
	defer func() {
		if recover() != nil {
			audio, err = nil, ErrInvalidMedia
		}
	}()
	audio = &nativeAudio{tags: map[string]string{}}
	err = audio.parse(ctx, io.NewSectionReader(f, 0, info.Size()))
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	var pe *os.PathError
	if errors.As(err, &pe) {
		return nil, pathError("read audio input", err)
	}
	if err != nil || audio.Codec == "" || audio.Duration <= 0 {
		return nil, ErrInvalidMedia
	}
	audio.RawTags = make(map[string][]string, len(audio.tags))
	audio.collectTags(audio.tags)
	audio.Tags = normalizeTags(audio.tags, nil)
	audio.HasCover = len(audio.cover) > 0
	return audio, nil
}

func (a *nativeAudio) parse(ctx context.Context, r *io.SectionReader) error {
	start, err := a.skipID3(r)
	if err != nil {
		return err
	}
	magic := make([]byte, 12)
	if _, err := r.ReadAt(magic, start); err != nil {
		return ErrInvalidMedia
	}
	switch {
	case bytes.Equal(magic[:4], []byte("fLaC")):
		return a.parseFLAC(ctx, io.NewSectionReader(r, start, r.Size()-start))
	case bytes.Equal(magic[:4], []byte("OggS")):
		return a.parseOgg(ctx, r)
	case bytes.Equal(magic[:4], []byte("RIFF")) && bytes.Equal(magic[8:], []byte("WAVE")):
		return a.parseWAV(ctx, r)
	case bytes.Equal(magic[:4], []byte("FORM")) && bytes.HasPrefix(magic[8:], []byte("AIF")):
		return a.parseAIFF(ctx, r)
	case bytes.Equal(magic[4:8], []byte("ftyp")):
		return a.parseMP4(ctx, r)
	}
	return a.parseFrames(ctx, r, start)
}

// skipID3 returns where the audio starts after any leading ID3v2 tags. Some
// taggers add a second tag in front of the first instead of replacing it.
func (a *nativeAudio) skipID3(r *io.SectionReader) (int64, error) {
	head := make([]byte, 10)
	for start := int64(0); ; {
		if _, err := r.ReadAt(head, start); err != nil {
			if errors.Is(err, io.EOF) {
				return 0, ErrInvalidMedia
			}
			return 0, err
		}
		if !bytes.Equal(head[:3], []byte("ID3")) || len(a.id3) == maxID3Tags {
			return start, nil
		}
		size := int64(head[6]&0x7f)<<21 | int64(head[7]&0x7f)<<14 | int64(head[8]&0x7f)<<7 | int64(head[9]&0x7f)
		size += 10
		if head[5]&0x10 != 0 { // A footer repeats the header.
			size += 10
		}
		a.id3 = append(a.id3, io.NewSectionReader(r, start, min(size, r.Size()-start)))
		start += size
	}
}

// samplesDuration converts a sample count without overflowing on long files.
func samplesDuration(samples uint64, rate int) time.Duration {
	if rate <= 0 {
		return 0
	}
	r := uint64(rate)
	whole := samples / r
	if whole > uint64(1<<31) {
		return 0
	}
	return time.Duration(whole)*time.Second + time.Duration(samples%r*uint64(time.Second)/r) // #nosec G115 -- bounded above.
}

func (a *nativeAudio) setBitrate(bytes int64) {
	if a.Duration > 0 {
		a.Bitrate = int64(float64(bytes) * 8 / a.Duration.Seconds())
	}
}
