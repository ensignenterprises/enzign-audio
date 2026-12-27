package ebooks

import (
	"context"
	"path/filepath"
	"unicode/utf8"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const (
	conflict       Error = "Reading changed on another device. Refresh before saving."
	invalidReading Error = "Invalid reading position or highlights"
)

func (s *Service) load(ctx context.Context, profile, id string) (apigen.EbookReading, error) {
	filename, err := s.filename(ctx, id)
	if err != nil {
		return apigen.EbookReading{}, err
	}
	return s.reading(ctx, profile, id, filename)
}

// filename is the name on the shelf of an available book.
func (s *Service) filename(ctx context.Context, id string) (string, error) {
	file, _, err := s.open(ctx, id)
	if err != nil {
		return "", err
	}
	return filepath.Base(file.Name()), file.Close()
}

func (s *Service) save(ctx context.Context, profile, id string, state apigen.EbookReading) (apigen.EbookReading, error) {
	if !validReading(state) {
		return state, invalidReading
	}
	filename, err := s.filename(ctx, id)
	if err != nil {
		return state, err
	}
	if state.Bookmarks == nil {
		// An app from before bookmarks saved the place. If the stored ones
		// change after this, so does the revision, and the write conflicts.
		stored, err := s.reading(ctx, profile, id, filename)
		if err != nil {
			return state, err
		}
		state.Bookmarks = stored.Bookmarks
	}
	return s.writeReading(ctx, profile, id, filename, state)
}

func validReading(state apigen.EbookReading) bool {
	if !validIndex(state.Chapter) || !validIndex(state.Item) || !validIndex(state.Offset) ||
		!validIndex(state.Revision) || state.Percent < 0 || state.Percent > 100 || state.Marks == nil || len(state.Marks) > 100 {
		return false
	}
	seen := map[[2]int]bool{}
	for _, mark := range state.Marks {
		key := [2]int{mark.Chapter, mark.Item}
		if seen[key] || !validIndex(mark.Chapter) || !validIndex(mark.Item) || utf8.RuneCountInString(mark.Note) > 512 {
			return false
		}
		seen[key] = true
	}
	return state.Bookmarks == nil || validBookmarks(*state.Bookmarks)
}

func validBookmarks(bookmarks []apigen.EbookBookmark) bool {
	if bookmarks == nil || len(bookmarks) > 100 {
		return false
	}
	seen := map[apigen.EbookBookmark]bool{}
	for _, at := range bookmarks {
		if seen[at] || !validIndex(at.Chapter) || !validIndex(at.Item) || !validIndex(at.Offset) {
			return false
		}
		seen[at] = true
	}
	return true
}

func validIndex(i int) bool { return i >= 0 && i <= 1<<30 }
