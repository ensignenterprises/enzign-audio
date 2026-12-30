// Package ebooks exposes the operator's shared folder to paired readers.
package ebooks

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync/atomic"
	"unicode"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

// Error describes a shelf failure without including private paths.
type Error string

func (e Error) Error() string { return string(e) }

const (
	unavailable Error = "Ebook shelf unavailable"
	missing     Error = "Ebook unavailable"
	invalid     Error = "Invalid shelf page"
)

// Service reads only direct children of a dedicated folder.
type Service struct {
	dir      atomic.Pointer[string]
	database *db.DB
}

// New leaves the shelf disabled when no folder is configured.
func New(dir string, database *db.DB) *Service {
	s := &Service{database: database}
	s.SetFolder(dir)
	return s
}

// SetFolder shares another folder. Empty shares none.
func (s *Service) SetFolder(dir string) { s.dir.Store(&dir) }

type item struct {
	book apigen.Ebook
	info fs.FileInfo
}

func describe(info fs.FileInfo) (item, bool) {
	name := info.Name()
	ext := filepath.Ext(name)
	format := strings.ToLower(strings.TrimPrefix(ext, "."))
	title := strings.TrimSpace(strings.TrimSuffix(name, ext))
	if !info.Mode().IsRegular() || info.Size() == 0 || strings.HasPrefix(name, ".") || title == "" ||
		!utf8.ValidString(title) || strings.IndexFunc(title, unicode.IsControl) >= 0 {
		return item{}, false
	}
	switch format {
	case "txt", "pdf", "epub":
	default:
		return item{}, false
	}
	id := fmt.Sprintf("%x", sha256.Sum256([]byte(fmt.Sprintf("%s\x00%d:%d", name, info.ModTime().UnixNano(), info.Size()))))
	return item{book: apigen.Ebook{Id: id, Title: title, Format: apigen.EbookFormat(format), SizeBytes: info.Size()}, info: info}, true
}

// Scan through a directory handle. Neither URL parameters nor titles become
// paths. A changed version must be selected again from a refreshed shelf.
func (s *Service) visit(ctx context.Context, visit func(*os.Root, item) bool) error {
	if *s.dir.Load() == "" {
		return nil
	}
	root, err := s.folder()
	if err != nil {
		return err
	}
	defer func() { _ = root.Close() }()
	dir, err := root.Open(".")
	if err != nil {
		return unavailable
	}
	defer func() { _ = dir.Close() }()
	for {
		entries, err := dir.ReadDir(128)
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil || ctx.Err() != nil {
			return unavailable
		}
		for _, e := range entries {
			if !e.Type().IsRegular() {
				continue
			}
			current, err := root.Lstat(e.Name())
			if err != nil {
				continue
			}
			if entry, ok := describe(current); ok && !visit(root, entry) {
				return nil
			}
		}
	}
}

func (s *Service) list(ctx context.Context, params apigen.ListEbooksParams) (apigen.EbookPage, error) {
	offset, limit := 0, 50
	if params.Offset != nil {
		offset = *params.Offset
	}
	if params.Limit != nil {
		limit = *params.Limit
	}
	if offset < 0 || limit < 1 || limit > 100 {
		return apigen.EbookPage{}, invalid
	}
	books := []apigen.Ebook{}
	filenames := map[string]string{}
	err := s.visit(ctx, func(_ *os.Root, i item) bool {
		books = append(books, i.book)
		filenames[i.book.Id] = i.info.Name()
		return true
	})
	if err != nil {
		return apigen.EbookPage{}, err
	}
	if err := s.nameReadings(ctx, filenames); err != nil {
		return apigen.EbookPage{}, err
	}
	slices.SortFunc(books, func(a, b apigen.Ebook) int {
		if order := strings.Compare(strings.ToLower(a.Title), strings.ToLower(b.Title)); order != 0 {
			return order
		}
		return strings.Compare(a.Id, b.Id)
	})
	offset = min(offset, len(books))
	end := min(offset+limit, len(books))
	page := apigen.EbookPage{Items: books[offset:end]}
	if end < len(books) {
		page.NextOffset = &end
	}
	return page, nil
}

func (s *Service) open(ctx context.Context, id string) (*os.File, int64, error) {
	var file *os.File
	var size int64
	err := s.visit(ctx, func(root *os.Root, i item) bool {
		if i.book.Id != id {
			return true
		}
		f, err := openBook(root, i.info.Name())
		if err != nil {
			return false
		}
		actual, err := f.Stat()
		if err != nil || !actual.Mode().IsRegular() || !os.SameFile(actual, i.info) || actual.Size() != i.info.Size() || !actual.ModTime().Equal(i.info.ModTime()) {
			_ = f.Close()
			return false
		}
		file, size = f, actual.Size()
		return false
	})
	if err != nil {
		return nil, 0, err
	}
	if file == nil {
		return nil, 0, missing
	}
	return file, size, nil
}

func (s *Service) folder() (*os.Root, error) {
	path := *s.dir.Load()
	info, err := os.Lstat(path)
	if err != nil || !info.IsDir() {
		return nil, unavailable
	}
	root, err := os.OpenRoot(path)
	if err != nil {
		return nil, unavailable
	}
	actual, err := root.Stat(".")
	if err != nil || !os.SameFile(info, actual) {
		_ = root.Close()
		return nil, unavailable
	}
	return root, nil
}
