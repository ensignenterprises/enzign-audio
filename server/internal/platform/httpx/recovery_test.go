package httpx

import (
	"bytes"
	"errors"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestLogRequestsRecoversWithoutDisclosingPanic(t *testing.T) {
	const private = "private-synthetic-title.flac"
	var logs bytes.Buffer
	log := slog.New(slog.NewJSONHandler(&logs, nil))
	mux := http.NewServeMux()
	mux.HandleFunc("GET /tracks/{file}", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Length", "1")
		w.Header().Set("X-Track-Name", private)
		panic(errors.New(private))
	})
	w := httptest.NewRecorder()
	h := LogRequests(log, ProblemOnUnmatched(mux))
	h.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/tracks/"+private, nil))
	problem := readProblem(t, w)
	if problem.Status != http.StatusInternalServerError || problem.Detail != nil {
		t.Fatalf("unexpected problem: %+v", problem)
	}
	if w.Header().Get("Content-Length") != "" || w.Header().Get("X-Track-Name") != "" ||
		strings.Contains(w.Body.String(), private) || strings.Contains(logs.String(), private) {
		t.Fatal("recovery retained private data or stale headers")
	}
	entries := readRequestLogs(t, &logs)
	id := w.Header().Get(RequestIDHeader)
	if id == "" || len(entries) != 2 || entries[0].Level != "ERROR" || entries[0].RequestID != id ||
		entries[1].RequestID != id || entries[1].Status != http.StatusInternalServerError ||
		entries[1].Route != "GET /tracks/{file}" || entries[1].Size != int64(w.Body.Len()) {
		t.Fatalf("unexpected recovery logs: %+v", entries)
	}
}

func TestLogRequestsAbortsAfterResponseWasFlushed(t *testing.T) {
	var logs bytes.Buffer
	log := slog.New(slog.NewJSONHandler(&logs, nil))
	mux := http.NewServeMux()
	mux.HandleFunc("GET /stream", func(w http.ResponseWriter, _ *http.Request) {
		if err := http.NewResponseController(w).Flush(); err != nil {
			t.Fatal(err)
		}
		panic("private decoder failure")
	})
	w := httptest.NewRecorder()
	h := LogRequests(log, ProblemOnUnmatched(mux))
	defer func() {
		if got := recover(); got != http.ErrAbortHandler { //nolint:errorlint // net/http requires the exact sentinel.
			t.Fatalf("panic after a flush was not converted to an abort: %v", got)
		}
		if !w.Flushed || w.Body.Len() != 0 || strings.Contains(logs.String(), "private decoder failure") {
			t.Fatal("recovery wrote a second response or logged the panic value")
		}
	}()
	h.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/stream", nil))
}
