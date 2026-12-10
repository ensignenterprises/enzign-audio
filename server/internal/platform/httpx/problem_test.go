package httpx

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

func TestWriteProblem(t *testing.T) {
	p := NewProblem(http.StatusConflict, "https://example.test/problems/conflict", "Conflict")
	detail, instance := "The item is already queued.", "/problems/example-occurrence"
	p.Detail, p.Instance = &detail, &instance
	w := httptest.NewRecorder()
	WriteProblem(w, p)
	got := readProblem(t, w)
	if got.Status != p.Status || got.Title != p.Title || got.Type == nil || *got.Type != *p.Type ||
		got.Detail == nil || *got.Detail != detail || got.Instance == nil || *got.Instance != instance {
		t.Fatalf("unexpected problem: %+v", got)
	}
}

type conflictError struct{}

func (conflictError) Error() string { return "synthetic service error" }

func TestMatchProblem(t *testing.T) {
	p := NewProblem(http.StatusConflict, "", "")
	wrapped := fmt.Errorf("processing item: %w", conflictError{})
	if got, ok := MatchProblem[conflictError](wrapped, p); !ok || got != p {
		t.Fatalf("MatchProblem(wrapped) = %+v, %t", got, ok)
	}
	if _, ok := MatchProblem[conflictError](errors.New("unrelated"), p); ok {
		t.Fatal("unrelated error matched")
	}
}

func TestProblemHandlersSuppressErrorDetails(t *testing.T) {
	for _, test := range []struct {
		handle func(http.ResponseWriter, *http.Request, error)
		status int
	}{
		{BadRequest, http.StatusBadRequest},
		{InternalError, http.StatusInternalServerError},
	} {
		t.Run(http.StatusText(test.status), func(t *testing.T) {
			const private = "private-track-name.flac"
			w := httptest.NewRecorder()
			req := httptest.NewRequest(http.MethodGet, "/"+private, nil)
			test.handle(w, req, errors.New(private))
			got := readProblem(t, w)
			if got.Status != test.status || got.Title != http.StatusText(test.status) || got.Type == nil || *got.Type != "about:blank" {
				t.Fatalf("unexpected problem: %+v", got)
			}
			if strings.Contains(w.Body.String(), private) {
				t.Fatal("response leaked private data")
			}
		})
	}
}

func readProblem(t *testing.T, w *httptest.ResponseRecorder) apigen.Problem {
	t.Helper()
	if got := w.Header().Get("Content-Type"); got != "application/problem+json" {
		t.Fatalf("content type = %q", got)
	}
	var p apigen.Problem
	if err := json.Unmarshal(w.Body.Bytes(), &p); err != nil {
		t.Fatal(err)
	}
	if p.Status != w.Code {
		t.Fatalf("problem status = %d, HTTP status = %d", p.Status, w.Code)
	}
	return p
}
