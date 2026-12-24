package updater

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

// Handler serves the updater's private socket. Jobs that requests start run
// until ctx ends, not until the request does.
func (u *Updater) Handler(ctx context.Context) http.Handler {
	answer := func(w http.ResponseWriter, err error) {
		w.Header().Set("Content-Type", "application/json")
		switch {
		case errors.Is(err, errNotOffer), errors.Is(err, errBusy):
			w.WriteHeader(http.StatusConflict)
		case err != nil:
			w.WriteHeader(http.StatusInternalServerError)
		}
		_ = json.NewEncoder(w).Encode(u.Status(ctx))
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET "+updateipc.StatusPath, func(w http.ResponseWriter, _ *http.Request) { answer(w, nil) })
	mux.HandleFunc("POST "+updateipc.CheckPath, func(w http.ResponseWriter, _ *http.Request) { answer(w, u.Check(ctx)) })
	mux.HandleFunc("POST "+updateipc.InstallPath, func(w http.ResponseWriter, r *http.Request) {
		var body updateipc.Install
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<10)).Decode(&body); err != nil {
			http.Error(w, "bad request", http.StatusBadRequest)
			return
		}
		answer(w, u.Install(ctx, body.Version))
	})
	return mux
}
