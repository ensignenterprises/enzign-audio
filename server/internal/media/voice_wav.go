package media

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/voiceclean"
)

const (
	voiceType      = "audio/wav"
	wavHeaderBytes = 44
)

func (r *voiceRecording) sectionBytes(section int) int64 {
	return min(voiceSectionBytes, r.Samples*2-int64(section)*voiceSectionBytes)
}

// voiceReader is a cleaned recording as one WAV file. Its length is known up
// front, and each section is cleaned when a player first reads it.
type voiceReader struct {
	ctx       context.Context
	voice     *voiceService
	recording *voiceRecording
	original  VerifiedFile
	position  int64
	section   int
	audio     []byte
	err       error
}

func (r *voiceReader) size() int64 { return wavHeaderBytes + r.recording.Samples*2 }

// Unchanged is false once a section fails, which breaks the stream off
// instead of letting a player take it for complete.
func (r *voiceReader) Unchanged() bool { return r.err == nil && r.original.Unchanged() }

// Close leaves the original to its owner.
func (r *voiceReader) Close() error { return nil }

func (r *voiceReader) Seek(offset int64, whence int) (int64, error) {
	switch whence {
	case io.SeekCurrent:
		offset += r.position
	case io.SeekEnd:
		offset += r.size()
	}
	if offset < 0 {
		return 0, errors.New("negative position")
	}
	r.position = offset
	return offset, nil
}

func (r *voiceReader) Read(p []byte) (int, error) {
	if r.err != nil {
		return 0, r.err
	}
	if r.position >= r.size() {
		return 0, io.EOF
	}
	var n int
	if r.position < wavHeaderBytes {
		n = copy(p, wavHeader(r.recording.Samples)[r.position:])
	} else {
		at := r.position - wavHeaderBytes
		section := int(at / voiceSectionBytes)
		if r.audio == nil || r.section != section {
			if r.audio, r.err = r.voice.read(r.ctx, r.recording, section); r.err != nil {
				return 0, r.err
			}
			r.section = section
		}
		n = copy(p, r.audio[at%voiceSectionBytes:])
	}
	r.position += int64(n)
	return n, nil
}

// read returns a section, cleaning it if needed, and moves the work on the
// rest of the recording to what follows it.
func (v *voiceService) read(ctx context.Context, recording *voiceRecording, section int) ([]byte, error) {
	// A stored section can be evicted between the two steps.
	for range 3 {
		if audio, ok := v.store.load(recording, section); ok {
			v.follow(recording, section)
			return audio, nil
		}
		audio, err := v.clean(ctx, recording, section, true)
		if err != nil {
			return nil, err
		}
		if audio != nil {
			v.follow(recording, section)
			return audio, nil
		}
	}
	return nil, errVoice
}

// follow cleans what comes after a section that a player has read. Players
// read the first one before they seek elsewhere, so it says nothing about
// where the listener is.
func (v *voiceService) follow(recording *voiceRecording, section int) {
	if section > 0 {
		v.cleanRest(recording, section+1, false)
	}
}

func wavHeader(samples int64) []byte {
	size := uint32(samples * 2) // #nosec G115 -- measure keeps it below 32 bits.
	header := make([]byte, 0, wavHeaderBytes)
	header = append(header, "RIFF"...)
	header = binary.LittleEndian.AppendUint32(header, size+wavHeaderBytes-8)
	header = append(header, "WAVEfmt "...)
	header = binary.LittleEndian.AppendUint32(header, 16)
	header = binary.LittleEndian.AppendUint16(header, 1) // PCM
	header = binary.LittleEndian.AppendUint16(header, 1) // mono
	header = binary.LittleEndian.AppendUint32(header, voiceclean.Rate)
	header = binary.LittleEndian.AppendUint32(header, voiceclean.Rate*2)
	header = binary.LittleEndian.AppendUint16(header, 2)
	header = binary.LittleEndian.AppendUint16(header, 16)
	header = append(header, "data"...)
	return binary.LittleEndian.AppendUint32(header, size)
}

func (s *Service) serveVoice(w http.ResponseWriter, r *http.Request, id string, source Source) error {
	recording, err := s.voice.open(r.Context(), id, voiceStamp(source))
	if err != nil {
		return err
	}
	reader := &voiceReader{ctx: r.Context(), voice: s.voice, recording: recording, original: source.File}
	err = s.serveOriginal(w, r, id, voiceType, Source{
		File: reader, Size: reader.size(), Stamp: "voice:" + recording.key, Modified: source.Modified,
	})
	if reader.err != nil {
		return reader.err
	}
	return err
}
