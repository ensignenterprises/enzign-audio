package ebooks

import (
	"context"
	"crypto/rand"
	"errors"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

const (
	badBook  Error = "Choose a nonempty TXT, EPUB or PDF file with a valid filename"
	tooLarge Error = "Books cannot exceed 32 MiB"
	exists   Error = "A file with that name already exists"
)

func validFilename(name string) bool {
	ext := filepath.Ext(name)
	if !utf8.ValidString(name) || len(name) > 200 || !filepath.IsLocal(name) ||
		strings.ContainsAny(name, "/\\:") || strings.HasPrefix(name, ".") ||
		strings.IndexFunc(name, unicode.IsControl) >= 0 || strings.TrimSpace(strings.TrimSuffix(name, ext)) == "" {
		return false
	}
	switch strings.ToLower(ext) {
	case ".txt", ".epub", ".pdf":
		return true
	}
	return false
}

// Publish a complete file by hard link. A racing uploader or an existing
// symlink can only cause a conflict, never a replacement or redirected write.
func (s *Service) upload(ctx context.Context, name string, body io.Reader) (apigen.Ebook, error) {
	var empty apigen.Ebook
	if !validFilename(name) || body == nil {
		return empty, badBook
	}
	root, err := s.folder()
	if err != nil {
		return empty, err
	}
	defer func() { _ = root.Close() }()
	temp := ".upload-" + rand.Text()
	file, err := root.OpenFile(temp, os.O_CREATE|os.O_WRONLY|os.O_EXCL, 0600)
	if err != nil {
		return empty, unavailable
	}
	defer func() { _ = root.Remove(temp) }()
	n, err := io.Copy(file, io.LimitReader(body, httpx.MaxEbookBytes+1))
	if err == nil && n > 0 && n <= httpx.MaxEbookBytes {
		err = file.Sync()
	}
	if closeErr := file.Close(); err != nil || closeErr != nil || ctx.Err() != nil {
		return empty, unavailable
	}
	if n > httpx.MaxEbookBytes {
		return empty, tooLarge
	}
	if n == 0 {
		return empty, badBook
	}
	if err := root.Link(temp, name); errors.Is(err, fs.ErrExist) {
		return empty, exists
	} else if err != nil {
		return empty, unavailable
	}
	info, err := root.Lstat(name)
	if err != nil {
		return empty, unavailable
	}
	entry, ok := describe(info)
	if !ok {
		return empty, unavailable
	}
	return entry.book, nil
}
