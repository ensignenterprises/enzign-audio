// Package filecache keeps files that can be made again, such as cover
// thumbnails, up to a size limit and across restarts.
package filecache

import (
	"cmp"
	"os"
	"path/filepath"
	"slices"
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

// evict makes some room at once, so that it does not run for every file.
func (c *Cache) evict() {
	if c.used <= c.limit {
		return
	}
	files := c.files()
	slices.SortFunc(files, func(a, b cachedFile) int { return a.modified.Compare(b.modified) })
	for _, file := range files {
		if c.used <= c.limit*9/10 {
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
