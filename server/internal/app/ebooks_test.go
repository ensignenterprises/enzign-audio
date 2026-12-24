package app

import (
	"log/slog"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestEbookShelf(t *testing.T) {
	cfg := config.Defaults()
	cfg.DataDir = t.TempDir()
	cfg.Remote = false
	cfg.EbookDir = t.TempDir()
	for _, name := range []string{"Alpha.pdf", "Bravo.epub", "Charlie.TXT", ".hidden.txt", "secret.db"} {
		if err := os.WriteFile(filepath.Join(cfg.EbookDir, name), []byte("test bytes"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	database, err := db.Open(filepath.Join(t.TempDir(), "books.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = database.Close() })
	app, err := New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, netip.AddrPort{})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = app.Close(t.Context()) })
	var page apigen.EbookPage
	base := APIBase + "/ebooks"
	libraryRequest(t, app, http.MethodGet, base+"?limit=2", 200, &page, cfg.EbookDir)
	if len(page.Items) != 2 || page.NextOffset == nil || *page.NextOffset != 2 || page.Items[0].Title != "Alpha" || page.Items[1].Format != "epub" {
		t.Fatal("wrong first page")
	}
	url := base + "/" + page.Items[0].Id + "/content"
	w := mediaRequest(t, app, http.MethodGet, url, nil, 200)
	if w.Body.String() != "test bytes" || w.Header().Get("Cache-Control") != "private, no-store" || w.Header().Get("Content-Disposition") != "attachment" {
		t.Fatal("incorrect ebook download")
	}
	page = apigen.EbookPage{}
	libraryRequest(t, app, http.MethodGet, base+"?offset=2", 200, &page, cfg.EbookDir)
	if len(page.Items) != 1 || page.NextOffset != nil || page.Items[0].Format != "txt" {
		t.Fatal("wrong second page")
	}
	mediaRequest(t, app, http.MethodGet, base+"?limit=101", nil, 400)
	mediaRequest(t, app, http.MethodGet, base+"/secret.db/content", nil, 404)
}

func TestEbookUploadAndProfileReading(t *testing.T) {
	h := householdWithShelf(t, t.TempDir())
	h.addMember("Member")
	member, _ := h.pair("Member")
	owner, _ := h.pair("Owner")
	tablet, _ := h.pair("Member")
	const upload = "/ebooks?filename=Example.txt"
	h.do(member, http.MethodPost, upload, "Denied", 403, nil)
	h.do(owner, http.MethodPost, "/ebooks?filename=..%2FExample.txt", "Denied", 400, nil)
	var book apigen.Ebook
	data := strings.Repeat("x", 70000)
	h.do(owner, http.MethodPost, upload, data, 201, &book)
	if book.SizeBytes != int64(len(data)) || book.Title != "Example" {
		t.Fatalf("upload = %+v", book)
	}
	h.do(owner, http.MethodPost, upload, "Replacement", 409, nil)
	path := "/me/ebooks/" + book.Id
	h.do("", http.MethodGet, path, "", 403, nil)
	h.do(owner, http.MethodGet, "/me/ebooks/missing", "", 404, nil)
	var state apigen.EbookReading
	h.do(member, http.MethodGet, path, "", 200, &state)
	if state.Revision != 0 || state.Marks == nil {
		t.Fatal("missing default state")
	}
	const saved = `{"chapter":1,"item":2,"percent":32,"offset":3,"revision":0,"marks":[{"chapter":1,"item":2,"note":"Revisit"}]}`
	h.do(member, http.MethodPut, path, saved, 200, &state)
	if state.Revision != 1 {
		t.Fatal("did not advance revision")
	}
	h.do(tablet, http.MethodPut, path, saved, 409, nil)
	h.do(tablet, http.MethodGet, path, "", 200, &state)
	if state.Item != 2 || state.Offset != 3 || state.Percent != 32 || len(state.Marks) != 1 || state.Marks[0].Note != "Revisit" {
		t.Fatal("reading state not restored")
	}
	h.do(tablet, http.MethodPut, path, strings.Replace(saved, `"revision":0`, `"revision":1`, 1), 200, &state)
	if state.Revision != 2 {
		t.Fatal("did not advance revision on update")
	}
	h.do(member, http.MethodPut, path, strings.Replace(saved, "32", "101", 1), 400, nil)
	h.do(owner, http.MethodGet, path, "", 200, &state)
	if state.Revision != 0 || len(state.Marks) != 0 {
		t.Fatal("reading state leaked to owner")
	}
}
