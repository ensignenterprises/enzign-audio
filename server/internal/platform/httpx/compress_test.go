package httpx

import (
	"compress/gzip"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func compressed(t *testing.T, method, accept string, handler http.HandlerFunc) *httptest.ResponseRecorder {
	t.Helper()
	w := httptest.NewRecorder()
	r := httptest.NewRequestWithContext(t.Context(), method, "/", nil)
	if accept != "" {
		r.Header.Set("Accept-Encoding", accept)
	}
	CompressJSON(handler).ServeHTTP(w, r)
	return w
}

func TestCompressJSON(t *testing.T) {
	long := `{"title":"` + strings.Repeat("synthetic ", 500) + `"}`
	send := func(kind, body string, status int) http.HandlerFunc {
		return func(w http.ResponseWriter, _ *http.Request) {
			w.Header().Set("Content-Type", kind)
			w.WriteHeader(status)
			// Encoders may write in pieces.
			for len(body) > 0 {
				n := min(len(body), 700)
				_, _ = io.WriteString(w, body[:n])
				body = body[n:]
			}
		}
	}
	for name, test := range map[string]struct {
		method, accept, kind, body string
		status                     int
		zipped                     bool
	}{
		"list":            {"GET", "gzip", "application/json", long, 200, true},
		"among others":    {"GET", "br, GZIP;q=0.5", "application/json; charset=utf-8", long, 200, true},
		"long problem":    {"GET", "gzip", "application/problem+json", long, 404, true},
		"short":           {"GET", "gzip", "application/json", `{"ok":true}`, 200, false},
		"not accepted":    {"GET", "", "application/json", long, 200, false},
		"refused":         {"GET", "gzip;q=0", "application/json", long, 200, false},
		"player":          {"GET", "identity", "audio/flac", long, 200, false},
		"audio":           {"GET", "gzip", "audio/flac", long, 206, false},
		"picture":         {"GET", "gzip", "image/jpeg", long, 200, false},
		"new credentials": {"POST", "gzip", "application/json", long, 201, false},
	} {
		t.Run(name, func(t *testing.T) {
			response := compressed(t, test.method, test.accept, send(test.kind, test.body, test.status))
			if response.Code != test.status || (response.Header().Get("Content-Encoding") == "gzip") != test.zipped {
				t.Fatalf("status %d, headers %v", response.Code, response.Header())
			}
			var body io.Reader = response.Body
			if test.zipped {
				if response.Header().Get("Vary") != "Accept-Encoding" {
					t.Fatalf("headers %v", response.Header())
				}
				var err error
				if body, err = gzip.NewReader(response.Body); err != nil {
					t.Fatal(err)
				}
			}
			if data, err := io.ReadAll(body); err != nil || string(data) != test.body {
				t.Fatalf("read %d bytes: %v", len(data), err)
			}
		})
	}
}

func TestCompressJSONWithoutBody(t *testing.T) {
	response := compressed(t, "GET", "gzip", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusNotModified)
	})
	if response.Code != http.StatusNotModified || response.Header().Get("Content-Encoding") != "" {
		t.Fatalf("status %d, headers %v", response.Code, response.Header())
	}
}

func TestCompressJSONStreams(t *testing.T) {
	server := httptest.NewServer(CompressJSON(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "audio/mp4")
		_, _ = io.WriteString(w, "first")
		if err := http.NewResponseController(w).Flush(); err != nil {
			t.Error(err)
		}
		<-r.Context().Done()
	})))
	defer server.Close()
	request, err := http.NewRequestWithContext(t.Context(), http.MethodGet, server.URL, nil)
	if err != nil {
		t.Fatal(err)
	}
	response, err := server.Client().Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = response.Body.Close() }()
	if data, err := io.ReadAll(io.LimitReader(response.Body, 5)); err != nil || string(data) != "first" {
		t.Fatalf("live audio waited: %q %v", data, err)
	}
}

func TestCompressJSONLeavesPanicsUnfinished(t *testing.T) {
	handler := LogRequests(slog.New(slog.DiscardHandler), CompressJSON(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"items":[`)
		panic("synthetic")
	})))
	w := httptest.NewRecorder()
	r := httptest.NewRequestWithContext(t.Context(), http.MethodGet, "/", nil)
	r.Header.Set("Accept-Encoding", "gzip")
	handler.ServeHTTP(w, r)
	if w.Code != http.StatusInternalServerError || strings.Contains(w.Body.String(), "items") {
		t.Fatalf("status %d: %s", w.Code, w.Body)
	}
}
