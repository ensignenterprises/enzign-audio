package app

import (
	"log/slog"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"testing"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

func TestEbookShelf(t *testing.T) {
	cfg := config.Defaults()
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
