package library

import (
	"bytes"
	"context"
	"errors"
	"image"
	"image/jpeg"
	_ "image/png" // Accept PNG covers as well as JPEG.
	"io"
	"net/http"
	"os"
	"path/filepath"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/audioproc"
	"golang.org/x/image/draw"
)

const (
	maxCoverBytes  = 12 << 20
	maxCoverPixels = 16_000_000
	coverEdge      = 768
)

type coverSource struct {
	id       string
	embedded bool
}

type coverService struct {
	catalog *Service
	ffmpeg  string
	slots   chan struct{}
}

// GetLibraryCover serves a re-encoded thumbnail without the original image's metadata.
func (h *HTTPHandlers) GetLibraryCover(ctx context.Context, req apigen.GetLibraryCoverRequestObject) (apigen.GetLibraryCoverResponseObject, error) {
	data, err := h.covers.thumbnail(ctx, req.Kind, req.ItemId)
	if errors.Is(err, errNotFound) {
		return apigen.GetLibraryCover404ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: problem(http.StatusNotFound, errNotFound)}, nil
	}
	if err != nil {
		return nil, err
	}
	return apigen.GetLibraryCover200ImagejpegResponse{Body: bytes.NewReader(data), ContentLength: int64(len(data))}, nil
}

func (s *coverService) thumbnail(ctx context.Context, kind apigen.GetLibraryCoverParamsKind, id string) ([]byte, error) {
	select {
	case s.slots <- struct{}{}:
		defer func() { <-s.slots }()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	source, err := s.catalog.store.coverSource(ctx, kind, id)
	if err != nil {
		return nil, err
	}
	audio, err := s.catalog.OpenTrack(ctx, source.id)
	if err != nil {
		return nil, errNotFound
	}
	defer func() { _ = audio.File.Close() }()
	if source.embedded {
		if data := s.embedded(ctx, audio.File.OSFile()); len(data) > 0 && audio.File.Unchanged() {
			return data, nil
		}
	}
	track, err := s.catalog.store.playbackTrack(ctx, source.id)
	if err != nil || !audio.File.Unchanged() || ctx.Err() != nil {
		return nil, errNotFound
	}
	return sidecar(track)
}

func sidecar(track playbackTrack) ([]byte, error) {
	var root rootScan
	root.Path = track.root
	if err := root.open(); err != nil {
		return nil, errNotFound
	}
	defer func() { _ = root.dir.Close() }()
	dir := filepath.Dir(filepath.FromSlash(track.path))
	for _, stem := range []string{"cover", "Cover", "folder", "Folder", "front", "Front"} {
		for _, ext := range []string{".jpg", ".jpeg", ".png", ".JPG", ".JPEG", ".PNG"} {
			if data := sidecarImage(root.dir, filepath.Join(dir, stem+ext)); len(data) > 0 && root.sameRoot() {
				return data, nil
			}
		}
	}
	return nil, errNotFound
}

func sidecarImage(root *os.Root, path string) []byte {
	before, err := root.Lstat(path)
	if err != nil || !before.Mode().IsRegular() || before.Size() > maxCoverBytes {
		return nil
	}
	file, err := openAudio(root, path)
	if err != nil {
		return nil
	}
	defer func() { _ = file.Close() }()
	info, err := file.Stat()
	if err != nil || !sameFile(before, info) {
		return nil
	}
	data, err := io.ReadAll(io.LimitReader(file, maxCoverBytes+1))
	if err != nil {
		return nil
	}
	after, err := file.Stat()
	if err != nil || !sameFile(before, after) {
		return nil
	}
	return jpegThumbnail(data)
}

// Copy only the picture packet. The verified audio handle stays seekable for
// containers with a trailing index. Never give FFmpeg a library pathname.
func (s *coverService) embedded(ctx context.Context, file *os.File) []byte {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	path := audioproc.DescriptorPath()
	args := []string{"-nostdin", "-v", "error", "-format_whitelist", audioproc.StandaloneFormats}
	if path == "" {
		args = append(args, "-protocol_whitelist", "fd", "-fd", "0", "-i", "fd:")
	} else {
		args = append(args, "-protocol_whitelist", "file", "-i", path)
	}
	args = append(args, "-map", "0:v:0", "-frames:v", "1", "-c:v", "copy", "-f", "image2pipe", "pipe:1")
	cmd := audioproc.Command(ctx, s.ffmpeg, args...)
	if path == "" {
		cmd.Stdin = file
	} else {
		cmd.ExtraFiles = []*os.File{file}
	}
	out, err := cmd.StdoutPipe()
	if err != nil || cmd.Start() != nil {
		return nil
	}
	data, readErr := io.ReadAll(io.LimitReader(out, maxCoverBytes+1))
	if readErr != nil || len(data) > maxCoverBytes {
		cancel()
	}
	if err := cmd.Wait(); err != nil || readErr != nil {
		return nil
	}
	return jpegThumbnail(data)
}

func jpegThumbnail(data []byte) []byte {
	if len(data) > maxCoverBytes {
		return nil
	}
	cfg, format, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || (format != "jpeg" && format != "png") || cfg.Width <= 0 || cfg.Height <= 0 || cfg.Width > maxCoverPixels/cfg.Height {
		return nil
	}
	src, _, err := image.Decode(bytes.NewReader(data))
	if err != nil {
		return nil
	}
	if longest := max(cfg.Width, cfg.Height); longest > coverEdge {
		dst := image.NewRGBA(image.Rect(0, 0, max(1, cfg.Width*coverEdge/longest), max(1, cfg.Height*coverEdge/longest)))
		draw.ApproxBiLinear.Scale(dst, dst.Bounds(), src, src.Bounds(), draw.Src, nil)
		src = dst
	}
	var out bytes.Buffer
	if jpeg.Encode(&out, src, &jpeg.Options{Quality: 85}) != nil {
		return nil
	}
	return out.Bytes()
}
