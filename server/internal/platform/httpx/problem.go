// Package httpx holds HTTP plumbing shared by all features.
package httpx

import (
	"encoding/json"
	"net/http"
)

// Problem is an RFC 9457 problem details response.
type Problem struct {
	Type   string `json:"type,omitempty"`
	Title  string `json:"title"`
	Status int    `json:"status"`
	Detail string `json:"detail,omitempty"`
}

// WriteProblem writes p as application/problem+json.
func WriteProblem(w http.ResponseWriter, p Problem) {
	w.Header().Set("Content-Type", "application/problem+json")
	w.WriteHeader(p.Status)
	_ = json.NewEncoder(w).Encode(p)
}

// BadRequest reports a request the contract layer could not parse.
func BadRequest(w http.ResponseWriter, _ *http.Request, err error) {
	WriteProblem(w, Problem{Title: "Bad request", Status: http.StatusBadRequest, Detail: err.Error()})
}

// InternalError reports a handler failure without leaking its details,
// which may contain library data.
func InternalError(w http.ResponseWriter, _ *http.Request, _ error) {
	WriteProblem(w, Problem{Title: "Internal server error", Status: http.StatusInternalServerError})
}
