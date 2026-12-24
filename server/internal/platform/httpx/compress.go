package httpx

import (
	"compress/gzip"
	"io"
	"mime"
	"net/http"
	"strconv"
	"strings"
	"sync"
)

// A shorter answer fits in one packet either way.
const minCompressed = 1 << 10

var gzipWriters = sync.Pool{New: func() any { return gzip.NewWriter(io.Discard) }}

// CompressJSON gzips JSON answers to GET requests for clients that accept it.
// Audio and pictures are compressed already and pass through untouched, as do
// answers to other methods, which can hold a new credential.
func CompressJSON(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet || !acceptsGzip(r.Header) {
			next.ServeHTTP(w, r)
			return
		}
		c := &compressWriter{ResponseWriter: w}
		next.ServeHTTP(c, r)
		// After a panic the answer must not look complete, so this isn't deferred.
		c.finish()
	})
}

func acceptsGzip(h http.Header) bool {
	for _, field := range h.Values("Accept-Encoding") {
		for coding := range strings.SplitSeq(field, ",") {
			name, params, _ := strings.Cut(coding, ";")
			if !strings.EqualFold(strings.TrimSpace(name), "gzip") {
				continue
			}
			quality, found := strings.CutPrefix(strings.TrimSpace(params), "q=")
			q, err := strconv.ParseFloat(quality, 64)
			return !found || (err == nil && q > 0)
		}
	}
	return false
}

// compressWriter holds the start of a JSON body until it is long enough to be
// worth compressing.
type compressWriter struct {
	http.ResponseWriter
	decided bool // the status line is on its way, or held with the body
	status  int  // the held status, or 0
	held    []byte
	gzip    *gzip.Writer
}

func (c *compressWriter) WriteHeader(code int) {
	if c.decided {
		return
	}
	if code < http.StatusOK {
		c.ResponseWriter.WriteHeader(code)
		return
	}
	c.decided = true
	if h := c.Header(); isJSON(h.Get("Content-Type")) {
		h.Add("Vary", "Accept-Encoding")
		if h.Get("Content-Encoding") == "" && code != http.StatusNoContent && code != http.StatusNotModified {
			c.status = code
			return
		}
	}
	c.ResponseWriter.WriteHeader(code)
}

func (c *compressWriter) Write(p []byte) (int, error) {
	c.WriteHeader(http.StatusOK)
	switch {
	case c.gzip != nil:
		return c.gzip.Write(p)
	case c.status == 0:
		return c.ResponseWriter.Write(p)
	case len(c.held)+len(p) < minCompressed:
		c.held = append(c.held, p...)
		return len(p), nil
	}
	h := c.Header()
	h.Del("Content-Length")
	h.Set("Content-Encoding", "gzip")
	c.ResponseWriter.WriteHeader(c.status)
	c.gzip = gzipWriters.Get().(*gzip.Writer)
	c.gzip.Reset(c.ResponseWriter)
	if _, err := c.gzip.Write(c.held); err != nil {
		return 0, err
	}
	return c.gzip.Write(p)
}

func (c *compressWriter) finish() {
	switch {
	case c.gzip != nil:
		// An error means the client is gone.
		_ = c.gzip.Close()
		c.gzip.Reset(io.Discard)
		gzipWriters.Put(c.gzip)
	case c.status != 0:
		c.ResponseWriter.WriteHeader(c.status)
		_, _ = c.ResponseWriter.Write(c.held)
	}
}

// FlushError sends what there is, except a held start, which goes out whole.
func (c *compressWriter) FlushError() error {
	if c.gzip != nil {
		if err := c.gzip.Flush(); err != nil {
			return err
		}
	} else if c.status != 0 {
		return nil
	}
	return http.NewResponseController(c.ResponseWriter).Flush()
}

func (c *compressWriter) Unwrap() http.ResponseWriter { return c.ResponseWriter }

func isJSON(contentType string) bool {
	kind, _, err := mime.ParseMediaType(contentType)
	return err == nil && (kind == "application/json" || kind == "application/problem+json")
}
