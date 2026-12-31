package httpx

import (
	"bytes"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"runtime"
	"strings"
	"testing"
)

type requestLog struct {
	Level     string `json:"level"`
	RequestID string `json:"request_id"`
	Method    string `json:"method"`
	Route     string `json:"route"`
	Status    int    `json:"status"`
	Size      int64  `json:"size"`
	Duration  int64  `json:"duration"`
	Path      string `json:"path"`
}

func TestRequestLoggingPrivacy(t *testing.T) {
	for _, level := range []slog.Level{slog.LevelInfo, slog.LevelDebug} {
		t.Run(level.String(), func(t *testing.T) {
			const path = "/tracks/Private%20Title.flac"
			const query = "private-query-token"
			const body = "private-body-token"
			const incomingID = "private-incoming-id"
			const response = "created"

			var logs bytes.Buffer
			log := slog.New(slog.NewJSONHandler(&logs, &slog.HandlerOptions{Level: level}))
			mux := http.NewServeMux()
			mux.HandleFunc("POST /tracks/{file}", func(w http.ResponseWriter, r *http.Request) {
				_, _ = io.Copy(io.Discard, r.Body)
				w.WriteHeader(http.StatusCreated)
				_, _ = io.WriteString(w, response)
			})
			h := LogRequests(log, ProblemOnUnmatched(mux))
			req := httptest.NewRequest(http.MethodPost, path+"?q="+query, strings.NewReader(body))
			req.Header.Set(RequestIDHeader, incomingID)
			w := httptest.NewRecorder()
			h.ServeHTTP(w, req)

			for _, secret := range []string{query, body, incomingID} {
				if strings.Contains(logs.String(), secret) {
					t.Fatalf("logs disclosed %q: %s", secret, &logs)
				}
			}
			entries := readRequestLogs(t, &logs)
			id := w.Header().Get(RequestIDHeader)
			if id == "" || id == incomingID {
				t.Fatalf("response request ID = %q", id)
			}
			info := entries[0]
			if info.Level != "INFO" || info.RequestID != id || info.Method != http.MethodPost ||
				info.Route != "POST /tracks/{file}" || info.Status != http.StatusCreated ||
				info.Size != int64(len(response)) || info.Duration < 0 || info.Duration == 0 && runtime.GOOS != "windows" || // a coarser clock
				info.Path != "" {
				t.Fatalf("unexpected info log: %+v", info)
			}
			if level == slog.LevelDebug {
				if len(entries) != 2 || entries[1].Level != "DEBUG" || entries[1].Path != path || entries[1].RequestID != id {
					t.Fatalf("expected a matching debug path: %+v", entries)
				}
			} else if len(entries) != 1 || strings.Contains(logs.String(), "Private") {
				t.Fatalf("info log includes the path: %s", &logs)
			}

			logs.Reset()
			missing := httptest.NewRecorder()
			h.ServeHTTP(missing, httptest.NewRequest(http.MethodGet, "/missing"+path, nil))
			entry := readRequestLogs(t, &logs)[0]
			if missing.Header().Get(RequestIDHeader) == id || entry.Route != "unmatched" ||
				entry.Status != http.StatusNotFound || entry.Size != int64(missing.Body.Len()) {
				t.Fatalf("unexpected unmatched request log: %+v", entry)
			}
		})
	}
}

func TestRequestLoggingTracksFinalStatusAndBodySize(t *testing.T) {
	for _, test := range []struct {
		method string
		handle http.HandlerFunc
		status int
		size   int64
	}{
		{http.MethodGet, func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "abc") }, http.StatusOK, 3},
		{http.MethodHead, func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "abc") }, http.StatusOK, 0},
		{http.MethodGet, func(w http.ResponseWriter, _ *http.Request) {
			w.WriteHeader(http.StatusEarlyHints)
			w.WriteHeader(http.StatusNoContent)
			w.WriteHeader(http.StatusInternalServerError)
		}, http.StatusNoContent, 0},
	} {
		var logs bytes.Buffer
		log := slog.New(slog.NewJSONHandler(&logs, nil))
		LogRequests(log, test.handle).ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(test.method, "/", nil))
		got := readRequestLogs(t, &logs)[0]
		if got.Status != test.status || got.Size != test.size {
			t.Errorf("%s log = %+v, want status %d and size %d", test.method, got, test.status, test.size)
		}
	}
}

func readRequestLogs(t *testing.T, logs *bytes.Buffer) []requestLog {
	t.Helper()
	decoder := json.NewDecoder(bytes.NewReader(logs.Bytes()))
	var entries []requestLog
	for decoder.More() {
		var entry requestLog
		if err := decoder.Decode(&entry); err != nil {
			t.Fatal(err)
		}
		entries = append(entries, entry)
	}
	if len(entries) == 0 {
		t.Fatal("no request logs")
	}
	return entries
}

// Go accepts any token as a method, so a nonstandard one could carry library
// content into the info log.
func TestRequestLoggingHidesCustomMethods(t *testing.T) {
	var logs bytes.Buffer
	log := slog.New(slog.NewJSONHandler(&logs, nil))
	h := LogRequests(log, ProblemOnUnmatched(http.NewServeMux()))
	h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("PRIVATE-TITLE.FLAC", "/api/v1/system/health", nil))
	if strings.Contains(logs.String(), "PRIVATE-TITLE") {
		t.Fatalf("logs disclosed the method: %s", &logs)
	}
	if got := readRequestLogs(t, &logs)[0].Method; got != "other" {
		t.Fatalf("method = %q, want other", got)
	}
}

// A request aborted before any response was sent isn't a success.
func TestRequestLoggingMarksEarlyAbort(t *testing.T) {
	var logs bytes.Buffer
	log := slog.New(slog.NewJSONHandler(&logs, nil))
	mux := http.NewServeMux()
	mux.HandleFunc("GET /abort", func(http.ResponseWriter, *http.Request) { panic(http.ErrAbortHandler) })
	h := LogRequests(log, ProblemOnUnmatched(mux))
	func() {
		defer func() { _ = recover() }()
		h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, "/abort", nil))
	}()
	if got := readRequestLogs(t, &logs)[0].Status; got != 0 {
		t.Fatalf("aborted request logged with status %d, want 0", got)
	}
	if !strings.Contains(logs.String(), `"aborted":true`) {
		t.Fatalf("aborted request not marked: %s", &logs)
	}
}
