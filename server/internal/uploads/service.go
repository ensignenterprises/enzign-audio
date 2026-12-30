// Package uploads adds files to library folders from the apps, in resumable
// chunks. Uploads in progress live in memory and in a staging folder inside
// the library folder; a server restart discards them.
package uploads

import (
	"context"
	"crypto/rand"
	"errors"
	"io"
	"log/slog"
	"os"
	"path"
	"slices"
	"sync"
	"sync/atomic"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/caller"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/probe"
)

// Error is a client-safe upload failure.
type Error string

func (e Error) Error() string { return string(e) }

const (
	errForbidden       Error = "Uploading needs an admin, or a member when the server allows member uploads"
	errRootNotFound    Error = "That library folder is not available"
	errRootUnavailable Error = "The server cannot open that library folder now"
	errReadOnly        Error = "The server cannot write to that library folder. Make it writable on the server first"
	errInvalidName     Error = "File and folder names must not be empty, start with a dot or contain slashes, control characters or :*?\"<>|"
	errExtension       Error = "This library folder does not take files of this type"
	errSize            Error = "The file is empty or larger than the server accepts"
	errNotFound        Error = "Upload not found. It may have expired or the server restarted; start it again"
	errBusy            Error = "Another request is using this upload. Wait for it, then try again"
	errOffset          Error = "Upload-Offset does not match the bytes the server holds. Read the upload and resend from its offset"
	errTooMuch         Error = "The chunk runs past the file's size"
	errIncomplete      Error = "The server does not have every byte yet"
	errCompleted       Error = "The upload is already finished"
	errTooMany         Error = "Too many unfinished uploads. Finish or cancel some first"
	errServerFull      Error = "The server is holding too many unfinished uploads. Try again later"
	errInvalidContent  Error = "The file's contents do not match its type, or the audio is not recognized. It was discarded"
	errUnplayable      Error = "This device can't play this kind of file, so it was not added"
	errTwinChanged     Error = "A library file this upload was compared with changed. Read the upload and resend from its offset"
	errNameTaken       Error = "Too many files with this name in the folder"
	errChunk           Error = "The chunk was cut short or too large. Read the upload and resend from its offset"
)

const (
	// DefaultMaxFileBytes is the largest file accepted, enough for long audiobooks.
	DefaultMaxFileBytes = 8 << 30
	// ChunkBytes is the largest body one append takes.
	ChunkBytes = 8 << 20
	// Expiry discards an upload nobody touched for this long.
	Expiry = 24 * time.Hour
	// maxOpen bounds unfinished uploads per profile.
	maxOpen = 16
	// maxReserved bounds the bytes all unfinished uploads may reserve together.
	maxReserved = 4 * DefaultMaxFileBytes
	// adminSocket owns uploads started over the local admin socket.
	adminSocket = "\x00admin-socket"
)

// Root is a library folder that can take uploads.
type Root struct {
	ID   string
	Path string
	Kind config.LibraryKind
}

// Library gives uploads the library folders and indexes finished files.
type Library interface {
	UploadRoots() []Root
	AudioExtensions() []string
	// IndexFiles scans only these root-relative files and returns the scan ID.
	IndexFiles(rootID string, paths []string) (string, error)
	// FilesOfSize lists the indexed files in a library folder of exactly size bytes.
	FilesOfSize(ctx context.Context, rootID string, size int64) ([]string, error)
}

// Prober checks that a file holds audio.
type Prober interface {
	ProbeFile(ctx context.Context, f *os.File) (probe.Result, error)
}

// Options are the server's upload settings.
type Options struct {
	// MemberUploads lets member profiles upload, not only admins.
	MemberUploads bool
	MaxFileBytes  int64
	Log           *slog.Logger
	Now           func() time.Time
}

// Upload is the state of one upload.
type Upload struct {
	ID, RootID, Path string
	Size, Offset     int64
	Completed        bool
	ExpiresAt        time.Time
	Indexed          bool
	Existing         bool // the library already had the file, at Path
	ScanID           string
}

type upload struct {
	Upload
	owner   string
	rootDir string
	folder  []string
	name    string
	touched time.Time
	busy    bool
	twins   []twin // library files equal to every byte received so far
}

// startOver forgets every byte, because the library file that stood in for
// them is no longer the same.
func (u *upload) startOver() { u.Offset, u.twins = 0, nil }

// Service tracks uploads in progress.
type Service struct {
	library Library
	prober  Prober
	opts    Options
	members atomic.Bool

	mu     sync.Mutex
	active map[string]*upload
	swept  map[string]bool // library folders whose stale parts were removed
}

// New returns an upload service.
func New(library Library, prober Prober, opts Options) *Service {
	if opts.MaxFileBytes <= 0 {
		opts.MaxFileBytes = DefaultMaxFileBytes
	}
	if opts.Now == nil {
		opts.Now = time.Now
	}
	if opts.Log == nil {
		opts.Log = slog.New(slog.DiscardHandler)
	}
	s := &Service{library: library, prober: prober, opts: opts, active: map[string]*upload{}, swept: map[string]bool{}}
	s.members.Store(opts.MemberUploads)
	return s
}

// AllowMembers changes whether members may upload. Turning it off also stops
// their unfinished uploads.
func (s *Service) AllowMembers(on bool) { s.members.Store(on) }

// owner returns who is uploading, or errForbidden.
func (s *Service) owner(ctx context.Context) (string, error) {
	// A revoked device's request is canceled before revocation returns.
	if ctx.Err() != nil {
		return "", errForbidden
	}
	c := caller.From(ctx)
	switch {
	case c.Kind == caller.LocalAdmin:
		return adminSocket, nil
	case c.Kind == caller.Device && c.ProfileID != "" && (c.Admin || s.members.Load()):
		return c.ProfileID, nil
	}
	return "", errForbidden
}

// Policy says whether the caller may upload, and where.
type Policy struct {
	Allowed bool
	Folders []Folder
}

// Folder is a library folder and the extensions it takes.
type Folder struct {
	Root
	Extensions []string
}

// Policy reports the caller's upload rights. Only paired devices and the
// admin socket may ask.
func (s *Service) Policy(ctx context.Context) (Policy, error) {
	c := caller.From(ctx)
	if ctx.Err() != nil || (c.Kind != caller.Device && c.Kind != caller.LocalAdmin) {
		return Policy{}, errForbidden
	}
	if _, err := s.owner(ctx); err != nil {
		return Policy{}, nil //nolint:nilerr // a member without upload rights gets allowed=false
	}
	p := Policy{Allowed: true}
	for _, r := range s.library.UploadRoots() {
		p.Folders = append(p.Folders, Folder{Root: r, Extensions: slices.Clone(s.library.AudioExtensions())})
	}
	return p, nil
}

// Request starts an upload.
type Request struct {
	RootID, FileName, Folder string
	Size                     int64
}

// Create reserves an upload and its part file.
func (s *Service) Create(ctx context.Context, req Request) (Upload, error) {
	owner, err := s.owner(ctx)
	if err != nil {
		return Upload{}, err
	}
	folder, ok := folderParts(req.Folder)
	if !ok || !safeName(req.FileName, maxFileName) {
		return Upload{}, errInvalidName
	}
	if req.Size <= 0 || req.Size > s.opts.MaxFileBytes {
		return Upload{}, errSize
	}
	roots := s.library.UploadRoots()
	i := slices.IndexFunc(roots, func(r Root) bool { return r.ID == req.RootID })
	if i < 0 {
		return Upload{}, errRootNotFound
	}
	r := roots[i]
	if !slices.Contains(s.library.AudioExtensions(), extension(req.FileName)) {
		return Upload{}, errExtension
	}
	dir, err := openRoot(r.Path)
	if err != nil {
		return Upload{}, err
	}
	defer func() { _ = dir.Close() }()
	twins, err := s.findTwins(ctx, dir, r, path.Join(folder...), req)
	if err != nil {
		return Upload{}, err
	}

	s.mu.Lock()
	defer s.mu.Unlock()
	s.expireLocked()
	open, reserved := 0, req.Size
	for _, u := range s.active {
		if !u.Completed {
			reserved += u.Size
			if u.owner == owner {
				open++
			}
		}
	}
	if open >= maxOpen {
		return Upload{}, errTooMany
	}
	if reserved > max(maxReserved, s.opts.MaxFileBytes) {
		return Upload{}, errServerFull
	}
	if !s.swept[r.ID] {
		sweepParts(dir, func(id string) bool { return s.active[id] != nil })
		s.swept[r.ID] = true
	}
	id := rand.Text()
	if err := createPart(dir, id); err != nil {
		return Upload{}, err
	}
	now := s.opts.Now()
	u := &upload{
		Upload: Upload{ID: id, RootID: r.ID, Path: path.Join(append(slices.Clone(folder), req.FileName)...), Size: req.Size},
		owner:  owner, rootDir: r.Path, folder: folder, name: req.FileName, touched: now, twins: twins,
	}
	u.ExpiresAt = now.Add(Expiry)
	s.active[id] = u
	s.opts.Log.Debug("upload started", "upload_id", id, "size", req.Size)
	return u.Upload, nil
}

// Get returns an upload the caller owns.
func (s *Service) Get(ctx context.Context, id string) (Upload, error) {
	owner, err := s.owner(ctx)
	if err != nil {
		return Upload{}, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.expireLocked()
	u := s.active[id]
	if u == nil || u.owner != owner {
		return Upload{}, errNotFound
	}
	return u.Upload, nil
}

// claim marks an owned upload busy, so only one request writes it at a time.
// Call release when done.
func (s *Service) claim(ctx context.Context, id string) (*upload, error) {
	owner, err := s.owner(ctx)
	if err != nil {
		return nil, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.expireLocked()
	u := s.active[id]
	switch {
	case u == nil || u.owner != owner:
		return nil, errNotFound
	case u.busy:
		return nil, errBusy
	}
	u.busy = true
	return u, nil
}

func (s *Service) release(u *upload, update func()) Upload {
	s.mu.Lock()
	defer s.mu.Unlock()
	if update != nil {
		update()
	}
	u.busy = false
	u.touched = s.opts.Now()
	u.ExpiresAt = u.touched.Add(Expiry)
	return u.Upload
}

// Append writes body at offset, which must equal the upload's offset. Bytes
// that arrived before a broken connection are kept, so the client resumes
// from the offset it reads back.
func (s *Service) Append(ctx context.Context, id string, offset int64, body io.Reader) (Upload, error) {
	u, err := s.claim(ctx, id)
	if err != nil {
		return Upload{}, err
	}
	switch {
	case u.Completed:
		return s.release(u, nil), errCompleted
	case offset != u.Offset:
		return s.release(u, nil), errOffset
	}
	chunk := contextReader{ctx, body}
	if len(u.twins) == 0 {
		written, err := appendPart(u, chunk)
		return s.release(u, func() { u.Offset += written }), err
	}
	written, twins, err := appendTwin(u, chunk)
	if errors.Is(err, errTwinChanged) {
		return s.release(u, u.startOver), err
	}
	got := s.release(u, func() { u.Offset, u.twins = u.Offset+written, twins })
	return got, err
}

func appendPart(u *upload, body io.Reader) (int64, error) {
	dir, err := openRoot(u.rootDir)
	if err != nil {
		return 0, err
	}
	defer func() { _ = dir.Close() }()
	f, err := dir.OpenFile(partPath(u.ID), os.O_WRONLY, fileMode)
	if err != nil {
		return 0, errNotFound
	}
	defer func() { _ = f.Close() }()
	// Drop any bytes past the recorded offset, such as from a failed write.
	if err := f.Truncate(u.Offset); err != nil {
		return 0, writeFailure(err)
	}
	if _, err := f.Seek(u.Offset, io.SeekStart); err != nil {
		return 0, err
	}
	remaining := u.Size - u.Offset
	written, err := io.Copy(f, io.LimitReader(body, remaining+1))
	if written > remaining {
		return 0, errors.Join(errTooMuch, f.Truncate(u.Offset))
	}
	if err != nil {
		// A broken connection or an oversized chunk. Bytes counted as written
		// are on disk in order, so the client resumes after them.
		return written, errors.Join(errChunk, writeFailure(err))
	}
	return written, nil
}

// contextReader stops reading once the request is canceled, such as when
// the device is revoked mid-chunk.
type contextReader struct {
	ctx context.Context //nolint:containedctx // scoped to one request body
	r   io.Reader
}

func (c contextReader) Read(p []byte) (int, error) {
	if err := c.ctx.Err(); err != nil {
		return 0, err
	}
	return c.r.Read(p)
}
