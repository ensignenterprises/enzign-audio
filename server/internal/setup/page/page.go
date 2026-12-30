// Package page serves the setup page (ADR 0030). Only the server program uses
// it: the engine inside the apps has no such page and leaves its files out.
package page

import (
	"crypto/rand"
	"crypto/sha256"
	"embed"
	"encoding/json"
	"io/fs"
	"log/slog"
	"net"
	"net/http"
	"path"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

const (
	// codeTTL is how long the browser has to open the page.
	codeTTL = 2 * time.Minute
	// maxCodes and maxKeys bound memory; the oldest goes first.
	maxCodes, maxKeys = 8, 16
	apiPrefix         = "/api/v1/"
	contentPolicy     = "default-src 'none'; script-src 'self'; style-src 'self'; img-src blob:; connect-src 'self'; " +
		"base-uri 'none'; form-action 'none'; frame-ancestors 'none'; require-trusted-types-for 'script'"
)

//go:embed web
var webFiles embed.FS

var fileTypes = map[string]string{
	"": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8",
}

type code struct {
	digest  [sha256.Size]byte
	expires time.Time
}

// Page is the setup page's own loopback listener. It is closed until someone
// with access to the admin socket asks for a code. Everything but the page's
// own files needs a key, which a code buys once.
type Page struct {
	log   *slog.Logger
	api   http.Handler // set by Serve
	files http.Handler
	// allowed matches the operations that the page itself uses. A key opens
	// nothing else, such as the library's contents or more setup codes.
	allowed *http.ServeMux

	mu     sync.Mutex
	host   string // the only accepted Host header
	server *http.Server
	codes  []code
	keys   [][sha256.Size]byte
	closed bool
}

// New returns a page that listens once someone asks for a code.
func New(log *slog.Logger) *Page {
	web, err := fs.Sub(webFiles, "web")
	if err != nil {
		panic(err) // the folder is compiled in
	}
	operations, err := fs.ReadFile(web, "operations.gen.js")
	if err != nil {
		panic(err)
	}
	return &Page{log: log, files: http.FileServerFS(web), allowed: allowedOperations(string(operations))}
}

var operationLine = regexp.MustCompile(`(?m)^  \w+: \["([A-Z]+)", "(/[^"]+)"\],$`)

func allowedOperations(script string) *http.ServeMux {
	mux := http.NewServeMux()
	for _, m := range operationLine.FindAllStringSubmatch(script, -1) {
		mux.HandleFunc(m[1]+" "+strings.TrimSuffix(apiPrefix, "/")+m[2], http.NotFound)
	}
	return mux
}

// NewCode returns the page's address with a fresh code in its fragment, which
// browsers never send to a server.
func (p *Page) NewCode(now time.Time) (string, time.Time, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if err := p.listenLocked(); err != nil {
		return "", time.Time{}, err
	}
	text, expires := rand.Text(), now.Add(codeTTL)
	p.codes = append(p.codes, code{sha256.Sum256([]byte(text)), expires})
	p.codes = p.codes[max(0, len(p.codes)-maxCodes):]
	return "http://" + p.host + "/#" + text, expires, nil
}

func (p *Page) listenLocked() error {
	if p.closed {
		return http.ErrServerClosed
	}
	if p.server != nil {
		return nil
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return err
	}
	server := &http.Server{
		Handler:           p,
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       30 * time.Second,
		IdleTimeout:       2 * time.Minute,
		MaxHeaderBytes:    16 << 10,
	}
	p.server, p.host = server, ln.Addr().String()
	go func() {
		err := server.Serve(ln)
		p.mu.Lock()
		defer p.mu.Unlock()
		if p.server == server { // it broke; the next code starts another
			p.log.Warn("the setup page stopped", "error", err)
			p.server = nil
		}
	}()
	return nil
}

// Serve sets the API that the page's requests reach. Call it before NewCode.
func (p *Page) Serve(api http.Handler) { p.api = api }

// Close stops the listener. Its codes and keys end with it.
func (p *Page) Close() {
	p.mu.Lock()
	server := p.server
	p.closed, p.server = true, nil
	p.mu.Unlock()
	if server != nil {
		_ = server.Close()
	}
}

// redeem trades a code for a key. A code works once.
func (p *Page) redeem(text string, now time.Time) (key string, ok bool) {
	digest := sha256.Sum256([]byte(text))
	p.mu.Lock()
	defer p.mu.Unlock()
	p.codes = slices.DeleteFunc(p.codes, func(c code) bool { return !now.Before(c.expires) })
	i := slices.IndexFunc(p.codes, func(c code) bool { return c.digest == digest })
	if i < 0 {
		return "", false
	}
	p.codes = slices.Delete(p.codes, i, i+1)
	key = rand.Text() + rand.Text()
	p.keys = append(p.keys, sha256.Sum256([]byte(key)))
	p.keys = p.keys[max(0, len(p.keys)-maxKeys):]
	return key, true
}

func (p *Page) hasKey(r *http.Request) bool {
	values := r.Header.Values("Authorization")
	if len(values) != 1 {
		return false
	}
	key, ok := strings.CutPrefix(values[0], "Bearer ")
	digest := sha256.Sum256([]byte(key))
	p.mu.Lock()
	defer p.mu.Unlock()
	return ok && slices.Contains(p.keys, digest)
}

// ownRequest rejects other websites. A page elsewhere can point its own name
// at this address (DNS rebinding), which the Host check stops, or send a
// request straight here, which carries its Origin.
func (p *Page) ownRequest(r *http.Request) bool {
	p.mu.Lock()
	host := p.host
	p.mu.Unlock()
	if r.Host != host {
		return false
	}
	origins := r.Header.Values("Origin")
	if len(origins) == 0 {
		return r.Method == http.MethodGet || r.Method == http.MethodHead
	}
	return len(origins) == 1 && origins[0] == "http://"+host
}

func (p *Page) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("Content-Security-Policy", contentPolicy)
	h.Set("Cache-Control", "no-store")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("Cross-Origin-Opener-Policy", "same-origin")
	h.Set("Cross-Origin-Resource-Policy", "same-origin")
	switch {
	case !p.ownRequest(r):
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusForbidden, "", ""))
	case r.URL.Path == "/session" && r.Method == http.MethodPost:
		p.startSession(w, r)
	case r.URL.Path == "/qr" && r.Method == http.MethodPost, strings.HasPrefix(r.URL.Path, apiPrefix):
		p.serveWithKey(w, r)
	case r.Method == http.MethodGet || r.Method == http.MethodHead:
		// Windows programs can change what the registry says .js is, and a
		// browser refuses a script of another type.
		if kind, ok := fileTypes[path.Ext(r.URL.Path)]; ok {
			h.Set("Content-Type", kind)
		}
		p.files.ServeHTTP(w, r)
	default:
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusNotFound, "", ""))
	}
}

func (p *Page) serveWithKey(w http.ResponseWriter, r *http.Request) {
	if !p.hasKey(r) {
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusUnauthorized, "", ""))
		return
	}
	if r.URL.Path == "/qr" {
		drawQR(w, r)
		return
	}
	if _, pattern := p.allowed.Handler(r); pattern == "" || r.URL.Path != path.Clean(r.URL.Path) {
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusForbidden, "", ""))
		return
	}
	r = r.WithContext(caller.With(r.Context(), caller.Caller{Kind: caller.LocalAdmin}))
	r.Header.Del("Authorization")
	p.api.ServeHTTP(w, r)
}

func (p *Page) startSession(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Code string `json:"code"`
	}
	err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<10)).Decode(&req)
	key, ok := p.redeem(req.Code, time.Now())
	if err != nil || !ok {
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusForbidden, "", ""))
		return
	}
	w.Header().Set("Content-Type", "application/json")
	if err := json.NewEncoder(w).Encode(map[string]string{"key": key}); err != nil {
		p.log.Debug("the setup page did not get its key", "error", err)
	}
}
