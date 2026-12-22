package media

import (
	"cmp"
	"encoding/json"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"sync"
	"time"
)

// voiceStore keeps cleaned sections across restarts, in one folder for each
// recording. Names come from hashes of opaque IDs. When the store is full,
// the sections that were played longest ago go first.
type voiceStore struct {
	dir   string
	limit int64
	mu    sync.Mutex
	used  int64
	// known holds details in memory, in case they can't be written.
	known map[string]voiceDetails
	// failed is when a write last failed, such as on a full disk.
	failed time.Time
}

const maxKnown = 1000

type voiceFile struct {
	path     string
	size     int64
	modified time.Time
}

func openVoiceStore(dir string, limit int64) (*voiceStore, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	s := &voiceStore{dir: dir, limit: limit, known: make(map[string]voiceDetails)}
	for _, file := range s.files() {
		if filepath.Ext(file.path) == ".tmp" {
			_ = os.Remove(file.path)
			continue
		}
		s.used += file.size
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.evict()
	return s, nil
}

// writable is false for a minute after a failed write. Cleaning ahead would
// only be thrown away then.
func (s *voiceStore) writable() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return time.Since(s.failed) > time.Minute
}

func (s *voiceStore) details(key string) (details voiceDetails, ok bool) {
	s.mu.Lock()
	details, ok = s.known[key]
	s.mu.Unlock()
	if ok {
		return details, true
	}
	data, err := os.ReadFile(filepath.Join(s.dir, key, "details.json")) // #nosec G304 -- key is a hash.
	if err != nil {
		return voiceDetails{}, false
	}
	err = json.Unmarshal(data, &details)
	return details, err == nil && details.Samples > 0 && details.Samples <= maxVoiceSamples
}

func (s *voiceStore) saveDetails(key string, details voiceDetails) {
	s.mu.Lock()
	if len(s.known) >= maxKnown {
		clear(s.known)
	}
	s.known[key] = details
	s.mu.Unlock()
	if data, err := json.Marshal(details); err == nil {
		s.write(filepath.Join(s.dir, key, "details.json"), data)
	}
}

func (s *voiceStore) path(recording *voiceRecording, section int) string {
	return filepath.Join(s.dir, recording.key, strconv.Itoa(section)+".pcm")
}

func (s *voiceStore) has(recording *voiceRecording, section int) bool {
	info, err := os.Stat(s.path(recording, section))
	return err == nil && info.Size() == recording.sectionBytes(section)
}

// load returns a stored section, or false if it has to be cleaned again.
func (s *voiceStore) load(recording *voiceRecording, section int) ([]byte, bool) {
	path := s.path(recording, section)
	data, err := os.ReadFile(path) // #nosec G304 -- the name is a hash and a number.
	if err != nil || int64(len(data)) != recording.sectionBytes(section) {
		return nil, false
	}
	now := time.Now()
	_ = os.Chtimes(path, now, now)
	return data, true
}

func (s *voiceStore) save(recording *voiceRecording, section int, audio []byte) {
	s.write(s.path(recording, section), audio)
}

func (s *voiceStore) write(path string, data []byte) {
	if err := s.replace(path, data); err != nil {
		s.mu.Lock()
		defer s.mu.Unlock()
		s.failed = time.Now()
	}
}

// replace writes a file whole, so a crash can't leave part of a section.
func (s *voiceStore) replace(path string, data []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	file, err := os.CreateTemp(filepath.Dir(path), "*.tmp")
	if err != nil {
		return err
	}
	_, err = file.Write(data)
	err = cmp.Or(err, file.Close())
	s.mu.Lock()
	defer s.mu.Unlock()
	replaced := int64(0)
	if info, statErr := os.Stat(path); statErr == nil {
		replaced = info.Size()
	}
	if err == nil {
		err = os.Rename(file.Name(), path)
	}
	if err != nil {
		_ = os.Remove(file.Name())
		return err
	}
	s.used += int64(len(data)) - replaced
	s.evict()
	return nil
}

// evict makes some room at once, so that it does not run for every section.
func (s *voiceStore) evict() {
	if s.used <= s.limit {
		return
	}
	files := s.files()
	slices.SortFunc(files, func(a, b voiceFile) int { return a.modified.Compare(b.modified) })
	for _, file := range files {
		if s.used <= s.limit*9/10 {
			break
		}
		if filepath.Ext(file.path) == ".pcm" && os.Remove(file.path) == nil {
			s.used -= file.size
		}
	}
	// A recording without any audio left has only its details.
	folders, _ := os.ReadDir(s.dir)
	for _, folder := range folders {
		path := filepath.Join(s.dir, folder.Name())
		entries, err := os.ReadDir(path)
		if err != nil || len(entries) != 1 || entries[0].Name() != "details.json" {
			continue
		}
		if info, err := entries[0].Info(); err == nil && time.Since(info.ModTime()) > time.Hour && os.RemoveAll(path) == nil {
			s.used -= info.Size()
		}
	}
}

func (s *voiceStore) files() []voiceFile {
	var files []voiceFile
	_ = filepath.WalkDir(s.dir, func(path string, entry fs.DirEntry, err error) error {
		if err != nil || entry.IsDir() {
			return nil //nolint:nilerr // Skip what can't be read.
		}
		if info, err := entry.Info(); err == nil {
			files = append(files, voiceFile{path, info.Size(), info.ModTime()})
		}
		return nil
	})
	return files
}
