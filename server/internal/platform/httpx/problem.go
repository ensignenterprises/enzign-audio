// Package httpx holds HTTP plumbing shared by all features.
package httpx

import (
	"encoding/json"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

// NewProblem builds an RFC 9457 response. Empty typeURI and title select
// about:blank and the standard HTTP status title. Detail and Instance can
// be set to client-safe values on the returned problem.
func NewProblem(status int, typeURI, title string) apigen.Problem {
	if typeURI == "" {
		typeURI = "about:blank"
	}
	if title == "" {
		title = http.StatusText(status)
	}
	return apigen.Problem{Type: &typeURI, Title: title, Status: status}
}

// MatchProblem maps a service error of type E, including wrapped errors,
// to the public problem chosen by the feature's HTTP handler.
func MatchProblem[E error](err error, problem apigen.Problem) (apigen.Problem, bool) {
	if _, ok := errors.AsType[E](err); ok {
		return problem, true
	}
	return apigen.Problem{}, false
}

// WriteProblem writes p as application/problem+json.
func WriteProblem(w http.ResponseWriter, p apigen.Problem) {
	w.Header().Set("Content-Type", "application/problem+json")
	w.WriteHeader(p.Status)
	_ = json.NewEncoder(w).Encode(p)
}

// BadRequest reports a request the contract layer could not parse.
func BadRequest(w http.ResponseWriter, _ *http.Request, err error) {
	if _, tooLarge := errors.AsType[*http.MaxBytesError](err); tooLarge {
		WriteProblem(w, NewProblem(http.StatusRequestEntityTooLarge, "", ""))
		return
	}
	problem := NewProblem(http.StatusBadRequest, "", "")
	detail := "The request does not match the API contract."
	problem.Detail = &detail
	WriteProblem(w, problem)
}

// InternalError reports a handler failure without leaking its details,
// which may contain library data.
func InternalError(w http.ResponseWriter, _ *http.Request, _ error) {
	WriteProblem(w, NewProblem(http.StatusInternalServerError, "", ""))
}
