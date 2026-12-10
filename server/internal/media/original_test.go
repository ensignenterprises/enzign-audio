package media

import (
	"bytes"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestOriginalRejectsChangedSource(t *testing.T) {
	for _, tc := range []struct {
		name       string
		readBefore bool
	}{
		{"before response", false},
		{"after first write", true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			input := &editingFile{Reader: bytes.NewReader([]byte("synthetic")), readBefore: tc.readBefore}
			r := httptest.NewRequestWithContext(t.Context(), http.MethodGet, "/", nil)
			w := httptest.NewRecorder()
			svc := New(nil, "")
			var abort any
			func() {
				defer func() { abort = recover() }()
				if err := svc.serveOriginal(w, r, "track", "audio/mpeg", Source{File: input}); err != nil {
					writeMediaError(w, r, err)
				}
			}()
			if tc.readBefore {
				if abort != http.ErrAbortHandler || w.Code != http.StatusOK || w.Body.String() != "syn" { //nolint:errorlint // Match the HTTP abort sentinel.
					t.Fatalf("partial stream ended with %v, status %d, body %q", abort, w.Code, w.Body)
				}
				return
			}
			if abort != nil || w.Code != http.StatusConflict || w.Header().Get("Content-Type") != "application/problem+json" ||
				w.Header().Get("ETag") != "" || w.Header().Get("Content-Length") != "" {
				t.Fatalf("changed stream returned %v, status %d, headers %v", abort, w.Code, w.Header())
			}
		})
	}
}

type editingFile struct {
	*bytes.Reader
	readBefore bool
	changed    bool
}

func (f *editingFile) Close() error    { return nil }
func (f *editingFile) Unchanged() bool { return !f.changed }

func (f *editingFile) Read(p []byte) (int, error) {
	if f.readBefore {
		f.readBefore = false
		return f.Reader.Read(p[:3])
	}
	f.changed = true
	return 0, ErrChanged
}
