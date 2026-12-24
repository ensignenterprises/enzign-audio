package httpx

import (
	"bytes"
	"crypto/sha256"
	"fmt"
	"net/http"
	"strings"
)

// TagJSON adds an ETag to the JSON answers that keep selects, so that a client
// can keep them and ask later whether they changed. It saves the transfer, not
// the work of making the answer.
func TagJSON(next http.Handler, keep func(*http.Request) bool) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet || !keep(r) {
			next.ServeHTTP(w, r)
			return
		}
		t := &tagWriter{ResponseWriter: w}
		next.ServeHTTP(t, r)
		// After a panic the answer must not look complete, so this isn't deferred.
		t.finish(r.Header.Values("If-None-Match"))
	})
}

// tagWriter holds a successful JSON answer until all of it is known.
type tagWriter struct {
	http.ResponseWriter
	decided, held bool
	body          bytes.Buffer
}

func (t *tagWriter) WriteHeader(code int) {
	if t.decided {
		return
	}
	t.decided = code >= http.StatusOK
	if t.held = code == http.StatusOK && isJSON(t.Header().Get("Content-Type")); !t.held {
		t.ResponseWriter.WriteHeader(code)
	}
}

func (t *tagWriter) Write(p []byte) (int, error) {
	t.WriteHeader(http.StatusOK)
	if t.held {
		return t.body.Write(p)
	}
	return t.ResponseWriter.Write(p)
}

func (t *tagWriter) finish(known []string) {
	if !t.held {
		return
	}
	// Weak, because the same answer can be sent compressed or not.
	tag := fmt.Sprintf(`W/"%x"`, sha256.Sum256(t.body.Bytes()))
	h := t.Header()
	h.Set("ETag", tag)
	h.Set("Cache-Control", "private, no-cache")
	for _, tags := range known {
		if strings.Contains(tags, tag) {
			h.Del("Content-Type")
			h.Del("Content-Length")
			t.ResponseWriter.WriteHeader(http.StatusNotModified)
			return
		}
	}
	t.ResponseWriter.WriteHeader(http.StatusOK)
	_, _ = t.ResponseWriter.Write(t.body.Bytes())
}

func (t *tagWriter) Unwrap() http.ResponseWriter { return t.ResponseWriter }
