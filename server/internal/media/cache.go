package media

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"hash"
	"io"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/filecache"
)

// Each temporary file vanishes when its last handle closes, at eviction or
// when the process exits, including after a crash.
type audioCache struct {
	mu          sync.Mutex
	dir         string
	limit, used int64
	entries     map[cacheKey]*copyFile
	ctx         context.Context
	cancel      context.CancelFunc
	job         chan struct{}
	interrupt   context.CancelFunc
	writers     chan struct{}
}

type cacheKey struct {
	id, stamp string
	stream    int
}

type copyFile struct {
	file    *os.File
	size    int64
	digest  string // empty until the encoder has finished
	readers int
	last    time.Time
}

// ConfigureCache enables temporary AAC copies. Call once before serving.
func (s *Service) ConfigureCache(parent context.Context, dir string, limit int64) {
	if limit <= 0 || dir == "" {
		return
	}
	ctx, cancel := context.WithCancel(parent)
	s.cache = &audioCache{writers: make(chan struct{}, transcodeLimit), dir: dir, limit: limit, entries: make(map[cacheKey]*copyFile), ctx: ctx, cancel: cancel}
}

// Close stops preparation. Active HTTP streams retain their files until release.
func (s *Service) Close(ctx context.Context) error {
	return errors.Join(s.voice.close(ctx), s.high.close(ctx), s.cache.close(ctx))
}

func (c *audioCache) close(ctx context.Context) error {
	if c == nil {
		return nil
	}
	c.cancel()
	done := make(chan struct{})
	go func() {
		defer close(done)
		c.mu.Lock()
		job := c.job
		for k, f := range c.entries {
			if f.digest != "" && f.readers == 0 {
				c.drop(k)
			}
		}
		c.mu.Unlock()
		if job != nil {
			<-job
		}
	}()
	select {
	case <-done:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func keyFor(id string, src Source) cacheKey { return cacheKey{id, src.Stamp, src.AudioStream} }

// needsConversion reports a codec that some app never plays itself. Others are
// converted only for a device that failed to play the file, once it asks.
func needsConversion(src Source) bool {
	return src.Codec == "alac" || strings.HasPrefix(src.Codec, "wma")
}

func (c *audioCache) drop(key cacheKey) {
	f := c.entries[key]
	delete(c.entries, key)
	// Keep the bytes charged until close completes. Never hold the
	// catalog lock while waiting for the filesystem.
	c.mu.Unlock()
	_ = f.file.Close()
	c.mu.Lock()
	c.used -= f.size
}

// Count in-flight bytes and limit descriptors even for tiny files.
func (c *audioCache) room(n int64, opening bool) bool {
	for c.used+n > c.limit || (opening && len(c.entries) >= 128) {
		var oldest *copyFile
		var victim cacheKey
		for key, f := range c.entries {
			if f.digest != "" && f.readers == 0 && (oldest == nil || f.last.Before(oldest.last)) {
				victim, oldest = key, f
			}
		}
		if oldest == nil {
			return false
		}
		c.drop(victim)
	}
	return true
}

type recording struct {
	cache *audioCache
	key   cacheKey
	entry *copyFile
	sum   hash.Hash
}

func (c *audioCache) begin(key cacheKey) *recording {
	if c == nil || key.id == "" || key.stamp == "" {
		return nil
	}
	c.mu.Lock()
	busy := c.ctx.Err() != nil || c.entries[key] != nil
	c.mu.Unlock()
	if busy {
		return nil
	}
	f, err := filecache.Vanishing(c.dir)
	if err != nil {
		return nil
	}
	c.mu.Lock()
	if !c.room(0, true) || c.ctx.Err() != nil || c.entries[key] != nil {
		c.mu.Unlock()
		_ = f.Close()
		return nil
	}
	defer c.mu.Unlock()
	entry := &copyFile{file: f}
	c.entries[key] = entry
	return &recording{c, key, entry, sha256.New()}
}

func (r *recording) Write(p []byte) (int, error) {
	if r.entry == nil {
		return 0, errTranscode
	}
	c := r.cache
	c.mu.Lock()
	n := int64(len(p))
	ok := c.ctx.Err() == nil && r.entry.size+n <= c.limit && c.room(n, false)
	if ok {
		c.used += n
		r.entry.size += n
	}
	c.mu.Unlock()
	if !ok {
		r.finish(false)
		return 0, errTranscode
	}
	written, err := r.entry.file.Write(p)
	if err != nil {
		r.finish(false)
		return written, err
	}
	return r.sum.Write(p)
}

func (r *recording) finish(success bool) {
	if r == nil || r.entry == nil {
		return
	}
	c := r.cache
	c.mu.Lock()
	defer c.mu.Unlock()
	if success && r.entry.size > 0 && c.ctx.Err() == nil {
		r.entry.digest = fmt.Sprintf("aac:%x", r.sum.Sum(nil))
		r.entry.last = time.Now()
	} else {
		c.drop(r.key)
	}
	r.entry = nil
}

type cachedReader struct {
	*io.SectionReader
	original VerifiedFile
	release  func()
}

func (f *cachedReader) Unchanged() bool { return f.original.Unchanged() }
func (f *cachedReader) Close() error    { f.release(); return nil }
func (f *cachedReader) Read(p []byte) (int, error) {
	if !f.Unchanged() {
		return 0, ErrChanged
	}
	n, err := f.SectionReader.Read(p)
	if !f.Unchanged() {
		return 0, ErrChanged
	}
	return n, err
}

// playingCopy returns the temporary copy that a request goes on in. A better
// one that was finished meanwhile must not take its place.
func (s *Service) playingCopy(r *http.Request, id string, source Source) (Source, bool) {
	named := r.Header.Get("If-Range") + strings.Join(r.Header.Values("If-None-Match"), ",")
	if named == "" {
		return Source{}, false
	}
	found, ok := s.cache.lookup(keyFor(id, source), source)
	if ok && !strings.Contains(named, entityTag(id, found)) {
		_ = found.File.Close()
		return Source{}, false
	}
	return found, ok
}

func (c *audioCache) lookup(key cacheKey, src Source) (Source, bool) {
	if c == nil {
		return Source{}, false
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	f := c.entries[key]
	if f == nil || f.digest == "" || c.ctx.Err() != nil {
		return Source{}, false
	}
	f.readers++
	f.last = time.Now()
	reader := &cachedReader{io.NewSectionReader(f.file, 0, f.size), src.File, sync.OnceFunc(func() {
		c.mu.Lock()
		defer c.mu.Unlock()
		f.readers--
		if c.ctx.Err() != nil && f.readers == 0 {
			c.drop(key)
		}
	})}
	return Source{File: reader, Size: f.size, Stamp: f.digest, Modified: src.Modified}, true
}
