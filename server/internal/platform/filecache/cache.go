// Package filecache keeps files that can be made again, such as cover
// thumbnails, up to a size limit and across restarts.
package filecache

import (
	"cmp"
	"errors"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"
)

// Cache is one folder of files. The ones read longest ago go first when it is
// full. A nil Cache holds nothing.
type Cache struct {
	dir   string
	limit int64
	mu    sync.Mutex
	used  int64
}

const unfinished = ".tmp"

// touchAfter keeps reads from writing to the disk every time.
const touchAfter = time.Hour

type cachedFile struct {
	path     string
	size     int64
	modified time.Time
}

// Open uses dir for up to limit bytes, creating it if needed.
func Open(dir string, limit int64) (*Cache, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	c := &Cache{dir: dir, limit: limit}
	for _, file := range c.files() {
		// A power cut can leave an empty file.
		if filepath.Ext(file.path) == unfinished || file.size == 0 {
			_ = os.Remove(file.path)
			continue
		}
		c.used += file.size
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.evict()
	return c, nil
}

// Get returns a file's bytes, or false. A key must be a plain file name that
// doesn't come from a request, such as a hash.
func (c *Cache) Get(key string) ([]byte, bool) {
	if c == nil {
		return nil, false
	}
	path := filepath.Join(c.dir, key)
	data, err := os.ReadFile(path) // #nosec G304 -- callers pass hashes.
	if err != nil || len(data) == 0 {
		return nil, false
	}
	if info, err := os.Stat(path); err == nil && time.Since(info.ModTime()) > touchAfter {
		now := time.Now()
		_ = os.Chtimes(path, now, now)
	}
	return data, true
}

// Put stores a file whole. Failing, as on a full disk, only means that the
// file has to be made again.
func (c *Cache) Put(key string, data []byte) {
	if c == nil || len(data) == 0 || int64(len(data)) > c.limit {
		return
	}
	file, err := os.CreateTemp(c.dir, "*"+unfinished)
	if err != nil {
		return
	}
	_, err = file.Write(data)
	if err == nil {
		err = file.Sync()
	}
	err = cmp.Or(err, file.Close())
	c.mu.Lock()
	defer c.mu.Unlock()
	path := filepath.Join(c.dir, key)
	replaced := int64(0)
	if info, statErr := os.Stat(path); statErr == nil {
		replaced = info.Size()
	}
	if err == nil {
		err = os.Rename(file.Name(), path)
	}
	if err != nil {
		_ = os.Remove(file.Name())
		return
	}
	c.used += int64(len(data)) - replaced
	c.evict()
}

// Find returns the name of a file that starts with prefix.
func (c *Cache) Find(prefix string) (string, bool) {
	if c == nil {
		return "", false
	}
	entries, _ := os.ReadDir(c.dir)
	for _, entry := range entries {
		if name := entry.Name(); strings.HasPrefix(name, prefix) && filepath.Ext(name) != unfinished {
			return name, true
		}
	}
	return "", false
}

// OpenFile opens a file for reading. It stays readable if it is evicted.
func (c *Cache) OpenFile(key string) (*os.File, bool) {
	if c == nil {
		return nil, false
	}
	path := filepath.Join(c.dir, key)
	file, err := os.Open(path) // #nosec G304 -- callers pass hashes.
	if err != nil {
		return nil, false
	}
	now := time.Now()
	_ = os.Chtimes(path, now, now)
	return file, true
}

// Unfinished names a new file in the folder for a program to write. Pass it to
// Adopt, or remove it. One that is left behind goes at the next start.
func (c *Cache) Unfinished() (string, error) {
	file, err := os.CreateTemp(c.dir, "*"+unfinished)
	if err != nil {
		return "", err
	}
	return file.Name(), file.Close()
}

// Adopt keeps a finished file under key, unless it is over the limit by itself.
func (c *Cache) Adopt(key, path string) error {
	info, err := os.Stat(path)
	if err != nil {
		return err
	}
	if info.Size() > c.limit {
		return errors.New("larger than the cache")
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	target, replaced := filepath.Join(c.dir, key), int64(0)
	if old, err := os.Stat(target); err == nil {
		replaced = old.Size()
	}
	if err := os.Rename(path, target); err != nil {
		return err
	}
	c.used += info.Size() - replaced
	c.evict()
	return nil
}

// MakeRoom lets go of files until size more bytes fit, or returns false if
// they never will.
func (c *Cache) MakeRoom(size int64) bool {
	if size > c.limit {
		return false
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.evictTo(c.limit - size)
	return true
}

// evict makes some room at once, so that it does not run for every file.
func (c *Cache) evict() {
	if c.used > c.limit {
		c.evictTo(c.limit * 9 / 10)
	}
}

func (c *Cache) evictTo(target int64) {
	if c.used <= target {
		return
	}
	files := c.files()
	slices.SortFunc(files, func(a, b cachedFile) int { return a.modified.Compare(b.modified) })
	for _, file := range files {
		if c.used <= target {
			return
		}
		if filepath.Ext(file.path) != unfinished && os.Remove(file.path) == nil {
			c.used -= file.size
		}
	}
}

func (c *Cache) files() []cachedFile {
	entries, _ := os.ReadDir(c.dir)
	files := make([]cachedFile, 0, len(entries))
	for _, entry := range entries {
		if info, err := entry.Info(); err == nil && info.Mode().IsRegular() {
			files = append(files, cachedFile{filepath.Join(c.dir, entry.Name()), info.Size(), info.ModTime()})
		}
	}
	return files
}
