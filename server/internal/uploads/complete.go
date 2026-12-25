package uploads

import (
	"context"
	"errors"
)

// Complete checks the finished file, moves it into the library folder and
// scans it. A file the library already has is discarded instead. Repeating it
// after success returns the same result.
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
	if len(u.twins) > 0 {
		if t, ok := unchangedTwin(u); ok {
			return s.keepTwin(u, t), nil
		}
		return s.release(u, u.startOver), errTwinChanged
	}
	placed, err := s.finish(ctx, u)
	if errors.Is(err, errInvalidContent) || errors.Is(err, errUnplayable) {
		s.discard(u)
		return Upload{}, err
	}
	if err != nil {
		return s.release(u, nil), err
	}
	scanID, indexed := s.index(u, placed)
	s.opts.Log.Info("upload completed", "upload_id", u.ID, "size", u.Size)
	return s.release(u, func() {
		u.Completed, u.Path, u.Indexed, u.ScanID = true, placed, indexed, scanID
	}), nil
}

// keepTwin finishes an upload of a file the library already has.
func (s *Service) keepTwin(u *upload, t twin) Upload {
	removePart(u)
	scanID, indexed := "", true
	if !t.indexed {
		scanID, indexed = s.index(u, t.path)
	}
	s.opts.Log.Info("upload was already in the library", "upload_id", u.ID, "size", u.Size)
	return s.release(u, func() {
		u.Completed, u.Existing, u.Path, u.Indexed, u.ScanID = true, true, t.path, indexed, scanID
	})
}

func (s *Service) index(u *upload, file string) (scanID string, ok bool) {
	scanID, err := s.library.IndexFiles(u.RootID, []string{file})
	if err != nil {
		s.opts.Log.Warn("could not scan an uploaded file", "upload_id", u.ID)
	}
	return scanID, err == nil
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
	err = s.checkContent(ctx, f)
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
