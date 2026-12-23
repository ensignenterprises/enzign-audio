package uploads

import (
	"context"
	"errors"
	"os"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// checkContent validates audio before it enters the library.
func (s *Service) checkContent(ctx context.Context, f *os.File) error {
	_, err := s.prober.ProbeFile(ctx, f)
	if errors.Is(err, probe.ErrUnsupported) {
		return errUnplayable
	}
	if errors.Is(err, probe.ErrInvalidMedia) {
		return errInvalidContent
	}
	return err
}
