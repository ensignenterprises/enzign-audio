package httpx

import (
	"net/http"
)

// ProblemOnUnmatched wraps a ServeMux so requests it can't route get RFC 9457
// problem responses, while keeping the mux's own status codes: 404 for
// unknown paths, 405 with an Allow header for a known path with the wrong method.
func ProblemOnUnmatched(mux http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mux.ServeHTTP(&unmatchedWriter{ResponseWriter: w, r: r}, r)
	})
}

// unmatchedWriter replaces the mux's plain-text 404/405 body. A request was
// unmatched when the mux left r.Pattern empty.
type unmatchedWriter struct {
	http.ResponseWriter
	r        *http.Request
	replaced bool
}

func (u *unmatchedWriter) WriteHeader(code int) {
	if u.r.Pattern == "" && (code == http.StatusNotFound || code == http.StatusMethodNotAllowed) {
		u.replaced = true
		u.Header().Del("X-Content-Type-Options")
		title := "Not found"
		if code == http.StatusMethodNotAllowed {
			title = "Method not allowed"
		}
		WriteProblem(u.ResponseWriter, Problem{Title: title, Status: code})
		return
	}
	u.ResponseWriter.WriteHeader(code)
}

func (u *unmatchedWriter) Write(b []byte) (int, error) {
	if u.replaced {
		return len(b), nil // drop the mux's plain-text body
	}
	return u.ResponseWriter.Write(b)
}

func (u *unmatchedWriter) Unwrap() http.ResponseWriter { return u.ResponseWriter }
