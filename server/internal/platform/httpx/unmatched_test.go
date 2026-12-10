package httpx

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestProblemOnUnmatched(t *testing.T) {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /tracks/{file}", func(w http.ResponseWriter, _ *http.Request) {
		WriteProblem(w, NewProblem(http.StatusNotFound, "https://example.test/problems/track-not-found", "Track unavailable"))
	})
	h := ProblemOnUnmatched(mux)
	for _, test := range []struct {
		method string
		path   string
		status int
		title  string
		allow  string
	}{
		{http.MethodGet, "/missing", http.StatusNotFound, "Not Found", ""},
		{http.MethodPost, "/tracks/missing", http.StatusMethodNotAllowed, "Method Not Allowed", "GET, HEAD"},
		{http.MethodGet, "/tracks/missing", http.StatusNotFound, "Track unavailable", ""},
	} {
		t.Run(test.method+" "+test.path, func(t *testing.T) {
			w := httptest.NewRecorder()
			h.ServeHTTP(w, httptest.NewRequest(test.method, test.path, nil))
			problem := readProblem(t, w)
			if problem.Status != test.status || problem.Title != test.title || w.Header().Get("Allow") != test.allow {
				t.Fatalf("status %d, title %q, Allow %q", problem.Status, problem.Title, w.Header().Get("Allow"))
			}
		})
	}
}
