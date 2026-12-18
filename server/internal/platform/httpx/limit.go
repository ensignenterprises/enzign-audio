package httpx

import (
	"net/http"
	"strings"
)

// MaxRequestBody is the default limit for small JSON objects.
const MaxRequestBody = 64 << 10

// MaxEbookBytes bounds streaming uploads to the household shelf.
const MaxEbookBytes = 32 << 20

// LimitRequestBodies limits each decoder before it can buffer oversized bodies.
func LimitRequestBodies(next http.Handler) http.Handler {
	return LimitRequestBodiesWith(next, func(*http.Request) int64 { return MaxRequestBody })
}

// LimitRequestBodiesWith sets route-specific limits while preserving the ebook limits.
func LimitRequestBodiesWith(next http.Handler, fallback func(*http.Request) int64) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		limit := fallback(r)
		switch {
		case r.Method == http.MethodPost && r.URL.Path == "/api/v1/ebooks":
			limit = MaxEbookBytes + 1 // let the uploader distinguish a full book from overflow
		case r.Method == http.MethodPut && strings.HasPrefix(r.URL.Path, "/api/v1/me/ebooks/"):
			limit = 1 << 20 // up to 100 notes, including JSON escape sequences
		}
		r.Body = http.MaxBytesReader(w, r.Body, limit)
		next.ServeHTTP(w, r)
	})
}
