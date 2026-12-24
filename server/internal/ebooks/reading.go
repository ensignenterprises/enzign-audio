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
	return s.writeReading(ctx, profile, id, filename, state)
}

func validReading(state apigen.EbookReading) bool {
	validIndex := func(i int) bool { return i >= 0 && i <= 1<<30 }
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
	return true
}
