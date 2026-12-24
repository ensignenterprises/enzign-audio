package media

import (
	"context"
	"crypto/sha256"
	"fmt"
	"net/http"
	"strconv"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

func entityTag(id string, source Source) string {
	if source.Tag != "" {
		return source.Tag
	}
	return fmt.Sprintf(`"%x"`, sha256.Sum256([]byte(id+":"+source.Stamp)))
}

func (s *Service) serveOriginal(w http.ResponseWriter, r *http.Request, id, contentType string, source Source) error {
	etag := entityTag(id, source)
	r = originalRequest(r, etag)
	w.Header().Set("Cache-Control", "private, no-cache")
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("Accept-Ranges", "bytes")
	w.Header().Set("ETag", etag)
	output := &originalWriter{ResponseWriter: w, ctx: r.Context(), stream: httpx.NewStreamWriter(w, s.pauseTimeout)}
	http.ServeContent(output, r, "", source.Modified, source.File)
	if !source.File.Unchanged() {
		if output.started {
			panic(http.ErrAbortHandler)
		}
		clearOriginalHeaders(w.Header())
		w.Header().Del("Accept-Ranges")
		w.Header().Del("Content-Range")
		return ErrChanged
	}
	if output.started {
		return nil
	}
	if output.status == http.StatusPartialContent && zeroSuffix(r.Header.Get("Range")) {
		w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", source.Size))
		output.status = http.StatusRequestedRangeNotSatisfiable
	}
	if output.status >= 400 {
		clearOriginalHeaders(w.Header())
		w.Header().Set("Cache-Control", "private, no-store")
		writeProblem(w, r.Method, httpx.NewProblem(output.status, "", ""))
		return nil
	}
	w.WriteHeader(output.status)
	return nil
}

func originalRequest(r *http.Request, etag string) *http.Request {
	request := r.Clone(r.Context())
	for _, field := range []string{"If-Match", "If-None-Match"} {
		if values := r.Header.Values(field); len(values) > 1 {
			request.Header.Set(field, strings.Join(values, ","))
		}
	}
	ranges, ifRange := r.Header.Values("Range"), r.Header.Values("If-Range")
	if r.Method != http.MethodGet || len(ranges) != 1 || strings.Contains(request.Header.Get("Range"), ",") ||
		(len(ifRange) > 0 && (len(ifRange) != 1 || strings.Trim(ifRange[0], " \t") != etag)) {
		request.Header.Del("Range")
	}
	request.Header.Del("If-Range")
	return request
}

// zeroSuffix reports a zero-length suffix range such as "bytes=-0". It
// parses the length the way net/http does, so forms like "-+0" match too.
func zeroSuffix(value string) bool {
	suffix, ok := strings.CutPrefix(value, "bytes=")
	suffix, negative := strings.CutPrefix(strings.TrimSpace(suffix), "-")
	n, err := strconv.ParseInt(strings.TrimSpace(suffix), 10, 64)
	return ok && negative && err == nil && n == 0
}

func clearOriginalHeaders(h http.Header) {
	for _, field := range []string{"Content-Length", "ETag", "Last-Modified"} {
		h.Del(field)
	}
}

// ServeContent commits the status before reading and discards copy errors.
// Hold that status until the first verified write, and replace its text errors.
type originalWriter struct {
	http.ResponseWriter
	ctx     context.Context
	stream  httpx.StreamWriter
	status  int
	started bool
}

func (w *originalWriter) WriteHeader(code int) { w.status = code }

func (w *originalWriter) Write(p []byte) (int, error) {
	if w.status >= 400 {
		return len(p), nil
	}
	if !w.started {
		w.ResponseWriter.WriteHeader(w.status)
		w.started = true
	}
	n, err := w.stream.WriteContext(w.ctx, p, false)
	if err != nil {
		panic(http.ErrAbortHandler)
	}
	return n, nil
}
