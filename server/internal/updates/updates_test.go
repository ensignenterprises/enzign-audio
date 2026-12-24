package updates

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/updateipc"
)

// updater answers on a socket like the real one, offering 0.2.0-dev.2.
func updater(t *testing.T) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "u.sock")
	ln, err := net.Listen("unix", path)
	if err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	offer := updateipc.Status{State: updateipc.Available, Channel: "beta", Version: "0.2.0-dev.2"}
	mux.HandleFunc("GET /status", func(w http.ResponseWriter, _ *http.Request) { _ = json.NewEncoder(w).Encode(offer) })
	mux.HandleFunc("POST /check", func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusConflict)
		_ = json.NewEncoder(w).Encode(offer)
	})
	mux.HandleFunc("POST /install", func(w http.ResponseWriter, r *http.Request) {
		var body updateipc.Install
		_ = json.NewDecoder(r.Body).Decode(&body)
		if body.Version != offer.Version {
			w.WriteHeader(http.StatusConflict)
			_ = json.NewEncoder(w).Encode(offer)
			return
		}
		_ = json.NewEncoder(w).Encode(updateipc.Status{State: updateipc.Installing, Version: body.Version, Step: updateipc.Downloading})
	})
	srv := &http.Server{Handler: mux}
	go func() { _ = srv.Serve(ln) }()
	t.Cleanup(func() { _ = srv.Close() })
	return path
}

func as(t *testing.T, admin bool) context.Context {
	return caller.With(t.Context(), caller.Caller{Kind: caller.Device, ProfileID: "p", Admin: admin})
}

func TestAdminsSeeAndInstallTheOffer(t *testing.T) {
	h, ctx := NewHandlers(New(updater(t), "0.2.0-dev.1")), as(t, true)
	got, err := h.GetServerUpdate(ctx, apigen.GetServerUpdateRequestObject{})
	seen, ok := got.(apigen.GetServerUpdate200JSONResponse)
	if err != nil || !ok || seen.State != apigen.ServerUpdateStateAvailable || *seen.Version != "0.2.0-dev.2" || seen.CurrentVersion != "0.2.0-dev.1" {
		t.Fatalf("got %+v, %v", got, err)
	}
	if got, err := h.CheckServerUpdate(ctx, apigen.CheckServerUpdateRequestObject{}); err != nil {
		t.Fatalf("a check while busy: %+v, %v", got, err)
	}
	install := func(version string) apigen.InstallServerUpdateResponseObject {
		got, err := h.InstallServerUpdate(ctx, apigen.InstallServerUpdateRequestObject{Body: &apigen.InstallServerUpdateRequest{Version: version}})
		if err != nil {
			t.Fatal(err)
		}
		return got
	}
	if got, ok := install("0.2.0-dev.2").(apigen.InstallServerUpdate202JSONResponse); !ok || got.State != apigen.ServerUpdateStateInstalling {
		t.Fatalf("got %+v", got)
	}
	if got, ok := install("0.1.0").(apigen.InstallServerUpdate409ApplicationProblemPlusJSONResponse); !ok {
		t.Fatalf("installed a version that is not on offer: %+v", got)
	}
}

func TestMembersNeverReachTheUpdater(t *testing.T) {
	s := New(updater(t), "0.2.0-dev.1")
	for _, ctx := range []context.Context{t.Context(), as(t, false)} {
		if _, err := s.Status(ctx); !errors.Is(err, errForbidden) {
			t.Errorf("status: %v", err)
		}
		if _, err := s.Check(ctx); !errors.Is(err, errForbidden) {
			t.Errorf("check: %v", err)
		}
		if _, err := s.Install(ctx, "0.2.0-dev.2"); !errors.Is(err, errForbidden) {
			t.Errorf("install: %v", err)
		}
	}
}

func TestServerWithoutAnUpdater(t *testing.T) {
	for _, socket := range []string{"", filepath.Join(t.TempDir(), "missing.sock")} {
		h := NewHandlers(New(socket, "0.2.0-dev.1"))
		got, err := h.GetServerUpdate(as(t, true), apigen.GetServerUpdateRequestObject{})
		if seen, ok := got.(apigen.GetServerUpdate200JSONResponse); err != nil || !ok || seen.State != apigen.ServerUpdateStateOff {
			t.Fatalf("got %+v, %v", got, err)
		}
	}
}
