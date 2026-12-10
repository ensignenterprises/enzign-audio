package media

import (
	"crypto/sha256"
	"fmt"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

func serveOriginal(w http.ResponseWriter, r *http.Request, id, contentType string, source Source) {
	w.Header().Set("Cache-Control", "private, no-cache")
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("Accept-Ranges", "bytes")
	etag := sha256.Sum256([]byte(id + ":" + source.Stamp))
	w.Header().Set("ETag", fmt.Sprintf(`"%x"`, etag))
	http.ServeContent(&originalWriter{ResponseWriter: w, method: r.Method}, r, "", source.Modified, source.File)
}

// ServeContent uses text for errors. Keep its range headers and give clients
// the same problem schema used by the other routes.
type originalWriter struct {
	http.ResponseWriter
	method  string
	problem bool
}

func (w *originalWriter) WriteHeader(code int) {
	if code < 400 {
		w.ResponseWriter.WriteHeader(code)
		return
	}
	w.problem = true
	for _, header := range []string{"Content-Length", "ETag", "Last-Modified"} {
		w.Header().Del(header)
	}
	w.Header().Set("Cache-Control", "private, no-store")
	writeProblem(w.ResponseWriter, w.method, httpx.NewProblem(code, "", ""))
}

func (w *originalWriter) Write(p []byte) (int, error) {
	if w.problem {
		return len(p), nil
	}
	return w.ResponseWriter.Write(p)
}
