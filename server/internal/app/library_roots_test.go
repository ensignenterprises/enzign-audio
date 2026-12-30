package app

import (
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Folder management can read folder names on the server and change what is
// indexed, so only admins may use it: never members or the TCP listener.
func TestLibraryFolderEndpointsNeedAdmin(t *testing.T) {
	managed := t.TempDir()
	application := newLibraryApp(t, []config.LibraryRoot{{Path: managed, Kind: config.Music}})

	send := func(who *caller.Caller, method, path, body string) *httptest.ResponseRecorder {
		t.Helper()
		ctx := t.Context()
		if who != nil {
			ctx = caller.With(ctx, *who)
		}
		req := httptest.NewRequestWithContext(ctx, method, APIBase+path, strings.NewReader(body))
		if body != "" {
			req.Header.Set("Content-Type", "application/json")
		}
		rec := httptest.NewRecorder()
		application.ServeHTTP(rec, req)
		return rec
	}
	member := &caller.Caller{Kind: caller.Device, ProfileID: "member"}
	device := &caller.Caller{Kind: caller.Device, ProfileID: "owner", Admin: true}
	local := &caller.Caller{Kind: caller.LocalAdmin}
	if rec := send(local, http.MethodGet, "/library/duplicates", ""); rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"items":[]`) {
		t.Fatalf("empty report: %d %s", rec.Code, rec.Body)
	}
	if rec := send(device, http.MethodGet, "/library/duplicates?limit=101", ""); rec.Code != http.StatusBadRequest {
		t.Fatalf("invalid limit: %d", rec.Code)
	}

	var list apigen.LibraryRootList
	rec := send(device, http.MethodGet, "/library/roots", "")
	if rec.Code != http.StatusOK || json.Unmarshal(rec.Body.Bytes(), &list) != nil {
		t.Fatalf("admin list = %d %s", rec.Code, rec.Body)
	}
	if list.SetupNeeded || len(list.Roots) != 1 || !list.Roots[0].Managed || !list.Roots[0].Available {
		t.Fatalf("roots = %+v", list)
	}
	rootPath := "/library/roots/" + list.Roots[0].Id
	addBody := `{"path":"` + filepath.ToSlash(managed) + `","kind":"spoken"}`

	for _, who := range []*caller.Caller{nil, member} {
		for _, op := range [][3]string{
			{http.MethodGet, "/library/roots", ""},
			{http.MethodGet, "/library/duplicates", ""},
			{http.MethodPost, "/library/roots", addBody},
			{http.MethodDelete, rootPath, ""},
			{http.MethodGet, "/library/folders", ""},
			{http.MethodGet, "/library/folders?path=" + filepath.ToSlash(managed), ""},
		} {
			if rec := send(who, op[0], op[1], op[2]); rec.Code != http.StatusForbidden || strings.Contains(rec.Body.String(), managed) {
				t.Errorf("caller %+v: %s %s = %d %s", who, op[0], op[1], rec.Code, rec.Body)
			}
		}
	}
	if rec := send(local, http.MethodDelete, rootPath, ""); rec.Code != http.StatusConflict {
		t.Fatalf("removing a managed root = %d %s", rec.Code, rec.Body)
	}
	if rec := send(local, http.MethodGet, "/library/folders", ""); rec.Code != http.StatusOK {
		t.Fatalf("local admin browse = %d %s", rec.Code, rec.Body)
	}
	if rec := send(local, http.MethodGet, "/library/folders?path=relative", ""); rec.Code != http.StatusBadRequest {
		t.Fatalf("relative browse = %d %s", rec.Code, rec.Body)
	}
	if rec := send(local, http.MethodPost, "/library/roots", `{"path":"relative","kind":"music"}`); rec.Code != http.StatusBadRequest {
		t.Fatalf("relative add = %d %s", rec.Code, rec.Body)
	}
	outside := os.DevNull
	if runtime.GOOS == "windows" {
		outside = `\\server.invalid\share`
	}
	if rec := send(local, http.MethodPost, "/library/roots", `{"path":`+quote(t, outside)+`,"kind":"music"}`); rec.Code != http.StatusNotFound {
		t.Fatalf("add outside the browser = %d %s", rec.Code, rec.Body)
	}
}

func TestSetupNeededWithoutRoots(t *testing.T) {
	application := newLibraryApp(t, nil)
	rec := httptest.NewRecorder()
	application.ServeHTTP(rec, httptest.NewRequestWithContext(caller.With(t.Context(), caller.Caller{Kind: caller.LocalAdmin}),
		http.MethodGet, APIBase+"/library/roots", nil))
	var list apigen.LibraryRootList
	if rec.Code != http.StatusOK || json.Unmarshal(rec.Body.Bytes(), &list) != nil || !list.SetupNeeded || len(list.Roots) != 0 {
		t.Fatalf("list = %d %s", rec.Code, rec.Body)
	}
}

func newLibraryApp(t *testing.T, roots []config.LibraryRoot) *App {
	t.Helper()
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = false
	cfg.LibraryRoots = roots
	database, err := db.Open(filepath.Join(t.TempDir(), "enzign-audio.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	application, err := New(t.Context(), cfg, slog.New(slog.NewTextHandler(io.Discard, nil)), database, netip.AddrPort{})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = application.Close(t.Context()) })
	return application
}
