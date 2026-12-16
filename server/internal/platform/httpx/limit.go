package httpx

import "net/http"

// MaxRequestBody is the largest request body the API accepts, except where
// a route opts into a larger limit. Most operations take a small JSON object.
const MaxRequestBody = 64 << 10

// LimitRequestBodies makes reading more than MaxRequestBody bytes of a
// request body fail, so a decoder never buffers an oversized body.
func LimitRequestBodies(next http.Handler) http.Handler {
	return LimitRequestBodiesBy(next, func(*http.Request) int64 { return MaxRequestBody })
}

// LimitRequestBodiesBy limits each request body to limit(r) bytes.
func LimitRequestBodiesBy(next http.Handler, limit func(*http.Request) int64) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.Body = http.MaxBytesReader(w, r.Body, limit(r))
		next.ServeHTTP(w, r)
	})
}
