package httpx

import "net/http"

// MaxRequestBody is the largest request body the API accepts. No operation
// takes more than a small JSON object.
const MaxRequestBody = 64 << 10

// LimitRequestBodies makes reading more than MaxRequestBody bytes of a
// request body fail, so a decoder never buffers an oversized body.
func LimitRequestBodies(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.Body = http.MaxBytesReader(w, r.Body, MaxRequestBody)
		next.ServeHTTP(w, r)
	})
}
