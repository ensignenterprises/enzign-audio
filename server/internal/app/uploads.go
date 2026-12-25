package app

import (
	"context"
	"io"
	"net/http"
	"strings"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/library"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
	"github.com/ensignenterprises/enzign-audio/server/internal/uploads"
)

// uploadLibrary gives uploads the library folders and targeted scans.
type uploadLibrary struct{ library *library.Service }

func (a uploadLibrary) UploadRoots() []uploads.Root {
	roots := a.library.UploadRoots()
	out := make([]uploads.Root, len(roots))
	for i, r := range roots {
		out[i] = uploads.Root(r)
	}
	return out
}

func (a uploadLibrary) AudioExtensions() []string { return a.library.AudioExtensions() }

func (a uploadLibrary) IndexFiles(rootID string, paths []string) (string, error) {
	scan, err := a.library.IndexFiles(rootID, paths)
	return scan.Id, err
}

func (a uploadLibrary) FilesOfSize(ctx context.Context, rootID string, size int64) ([]string, error) {
	return a.library.FilesOfSize(ctx, rootID, size)
}

// chunkIdleTimeout ends a chunk whose connection sends nothing for this long,
// such as one dropped when the phone leaves home Wi-Fi, so the upload is free
// for the app's retry. A slow but moving chunk keeps going. Other requests
// keep the server's 30-second limit.
const chunkIdleTimeout = 20 * time.Second

// uploadChunk reports whether r sends an upload chunk (PATCH /uploads/{id}).
func uploadChunk(r *http.Request) bool {
	id, ok := strings.CutPrefix(r.URL.Path, APIBase+"/uploads/")
	return ok && r.Method == http.MethodPatch && id != "" && !strings.Contains(id, "/")
}

// limitBodies lets upload chunks through at their own size and read time.
func limitBodies(next http.Handler) http.Handler {
	limited := httpx.LimitRequestBodiesWith(next, func(r *http.Request) int64 {
		if uploadChunk(r) {
			return uploads.ChunkBytes
		}
		return httpx.MaxRequestBody
	})
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if uploadChunk(r) {
			r.Body = &idleBody{ReadCloser: r.Body, rc: http.NewResponseController(w)}
		}
		limited.ServeHTTP(w, r)
	})
}

// idleBody re-arms the connection's read deadline before each read. Not
// every listener supports deadlines; those keep their own.
type idleBody struct {
	io.ReadCloser
	rc *http.ResponseController
}

func (b *idleBody) Read(p []byte) (int, error) {
	_ = b.rc.SetReadDeadline(time.Now().Add(chunkIdleTimeout))
	return b.ReadCloser.Read(p)
}
