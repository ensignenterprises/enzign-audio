package uploads

import (
	"context"
	"errors"
	"slices"
)

// Complete checks the finished file, moves it into the library folder and
// scans it. Repeating it after success returns the same result.
func (s *Service) Complete(ctx context.Context, id string) (Upload, error) {
	u, err := s.claim(ctx, id)
	if err != nil {
		return Upload{}, err
	}
	switch {
	case u.Completed:
		return s.release(u, nil), nil
	case u.Offset != u.Size:
		return s.release(u, nil), errIncomplete
	}
	placed, err := s.finish(ctx, u)
	if errors.Is(err, errInvalidContent) {
		s.discard(u)
		return Upload{}, err
	}
	if err != nil {
		return s.release(u, nil), err
	}
	ext := extension(u.name)
	var scanID string
	indexed := false
	if slices.Contains(s.library.AudioExtensions(), ext) {
		scanID, err = s.library.IndexFiles(u.RootID, []string{placed})
		indexed = err == nil
		if err != nil {
			s.opts.Log.Warn("could not scan an uploaded file", "upload_id", u.ID, "error", err)
		}
	}
	s.opts.Log.Info("upload completed", "upload_id", u.ID, "size", u.Size)
	return s.release(u, func() {
		u.Completed, u.Path, u.Indexed, u.ScanID = true, placed, indexed, scanID
	}), nil
}

// finish checks the part file's content and moves it into place.
func (s *Service) finish(ctx context.Context, u *upload) (string, error) {
	dir, err := openRoot(u.rootDir)
	if err != nil {
		return "", err
	}
	defer func() { _ = dir.Close() }()
	f, err := dir.Open(partPath(u.ID))
	if err != nil {
		return "", errNotFound
	}
	err = s.checkContent(ctx, f, extension(u.name))
	_ = f.Close()
	if err != nil {
		return "", err
	}
	return place(dir, u.ID, u.folder, u.name)
}

// Cancel discards an unfinished upload, or forgets a finished one.
func (s *Service) Cancel(ctx context.Context, id string) error {
	u, err := s.claim(ctx, id)
	if err != nil {
		return err
	}
	s.discard(u)
	return nil
}

// discard forgets a claimed upload and removes its part file.
func (s *Service) discard(u *upload) {
	s.mu.Lock()
	delete(s.active, u.ID)
	s.mu.Unlock()
	if !u.Completed {
		removePart(u)
	}
}

func removePart(u *upload) {
	if dir, err := openRoot(u.rootDir); err == nil {
		_ = dir.Remove(partPath(u.ID))
		_ = dir.Close()
	}
}

// expireLocked drops uploads nobody touched within Expiry. s.mu must be held.
func (s *Service) expireLocked() {
	now := s.opts.Now()
	for id, u := range s.active {
		if !u.busy && now.Sub(u.touched) > Expiry {
			delete(s.active, id)
			if !u.Completed {
				removePart(u)
			}
		}
	}
}
