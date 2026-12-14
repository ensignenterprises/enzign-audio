package localaudio

import (
	"crypto/sha256"
	"encoding/hex"
	"io"
	"os"
	"path"
	"path/filepath"
	"strings"

	"golang.org/x/text/cases"
)

// Track is one playable file in this server's library.
type Track struct {
	ID         string
	Path       string // absolute
	AlbumID    string
	BookID     string
	Size       int64
	DurationMS int64
	Title      string
	Artist     string
	Collection string
}

// Mount maps a folder as Local Audio saw it to the same folder as this
// server sees it, such as /media to /library.
type Mount struct {
	From, To string
}

// Method says how a Local Audio file was matched.
type Method string

// Match methods, most reliable first.
const (
	ByPath    Method = "path"
	ByContent Method = "content"
	ByTags    Method = "tags"
)

// tagSlack is how far durations may differ for a tag match.
const tagSlack = 2000

type matched struct {
	track  *Track
	method Method
}

// matcher assigns each Local Audio file at most one library track, and each
// track to at most one file.
type matcher struct {
	byAsset map[string]matched
	used    map[string]bool
	hash    func(path string) (string, error)
	sums    map[string]string // track path -> SHA-256
}

// match runs every strategy over all files: paths first for all files, so a
// fallback never claims a track another file matches exactly.
func match(snap *snapshot, tracks []Track, mounts []Mount, hash func(string) (string, error)) *matcher {
	m := &matcher{byAsset: map[string]matched{}, used: map[string]bool{}, hash: hash, sums: map[string]string{}}
	fold := cases.Fold()
	roots := map[string]string{}
	for _, r := range snap.Roots {
		roots[r.ID] = r.Path
	}
	byPath := map[string][]*Track{}
	bySize := map[int64][]*Track{}
	byTags := map[string][]*Track{}
	for i := range tracks {
		t := &tracks[i]
		p := filepath.Clean(t.Path)
		byPath[p] = append(byPath[p], t)
		bySize[t.Size] = append(bySize[t.Size], t)
		k := tagKey(fold, t.Title, t.Artist, t.Collection)
		byTags[k] = append(byTags[k], t)
	}
	for _, a := range snap.Assets {
		base, ok := roots[a.RootID]
		if !ok {
			continue
		}
		// Map the whole path, so a mount for a folder inside the root wins.
		candidates := byPath[mapPath(path.Join(base, a.RelPath), mounts)]
		m.unique(a.ID, ByPath, candidates, func(t *Track) (bool, bool) { return len(candidates) == 1 || kindFits(a, t), true })
	}
	for _, a := range snap.Assets {
		if _, done := m.byAsset[a.ID]; done || a.SHA256 == "" {
			continue
		}
		m.unique(a.ID, ByContent, bySize[a.Size], func(t *Track) (bool, bool) {
			sum, err := m.hashOf(t)
			return err == nil && strings.EqualFold(sum, a.SHA256), err == nil
		})
	}
	for _, a := range snap.Assets {
		rec, ok := snap.AssetRecording[a.ID]
		if _, done := m.byAsset[a.ID]; done || !ok {
			continue
		}
		tg := snap.RecordingTags[rec]
		if strings.TrimSpace(tg.Title) == "" {
			continue
		}
		duration := a.DurationMS
		if duration == 0 {
			duration = tg.DurationMS
		}
		m.unique(a.ID, ByTags, byTags[tagKey(fold, tg.Title, tg.Artist, tg.Album)], func(t *Track) (bool, bool) {
			d := t.DurationMS - duration
			return d >= -tagSlack && d <= tagSlack, true
		})
	}
	return m
}

func (m *matcher) claim(assetID string, t *Track, method Method) {
	m.byAsset[assetID] = matched{track: t, method: method}
	m.used[t.ID] = true
}

// unique claims the only unused candidate that fits. A candidate that
// can't be checked (known false) makes the match unsafe, so nothing is
// claimed.
func (m *matcher) unique(assetID string, method Method, candidates []*Track, fits func(*Track) (ok, known bool)) {
	var found *Track
	for _, t := range candidates {
		if m.used[t.ID] {
			continue
		}
		ok, known := fits(t)
		if !known {
			return
		}
		if !ok {
			continue
		}
		if found != nil {
			return
		}
		found = t
	}
	if found != nil {
		m.claim(assetID, found, method)
	}
}

func (m *matcher) hashOf(t *Track) (string, error) {
	if sum, ok := m.sums[t.Path]; ok {
		return sum, nil
	}
	sum, err := m.hash(t.Path)
	if err == nil {
		m.sums[t.Path] = sum
	}
	return sum, err
}

func (m *matcher) track(assetID string) (*Track, Method, bool) {
	x, ok := m.byAsset[assetID]
	return x.track, x.method, ok
}

// mapPath rewrites a Local Audio container path with the longest matching mount.
func mapPath(p string, mounts []Mount) string {
	p = path.Clean(p)
	var best Mount
	found := false
	for _, mt := range mounts {
		from := path.Clean(mt.From)
		if (p == from || strings.HasPrefix(p, strings.TrimSuffix(from, "/")+"/")) && (!found || len(from) > len(best.From)) {
			best, found = Mount{From: from, To: mt.To}, true
		}
	}
	if !found {
		return filepath.FromSlash(p)
	}
	return filepath.Join(best.To, filepath.FromSlash(strings.TrimPrefix(p, best.From)))
}

// kindFits picks between two index entries for the same file (one file
// under two roots): music goes to the album track, spoken to the book track.
func kindFits(a asset, t *Track) bool {
	switch a.MediaKind {
	case "spoken":
		return t.BookID != ""
	case "music":
		return t.AlbumID != ""
	}
	return true
}

func tagKey(fold cases.Caser, title, artist, album string) string {
	norm := func(s string) string { return strings.Join(strings.Fields(fold.String(s)), " ") }
	return norm(title) + "\x00" + norm(artist) + "\x00" + norm(album)
}

// HashFile returns the SHA-256 of a file as lowercase hex, the digest Local
// Audio stores as file_sha256_v1.
func HashFile(p string) (string, error) {
	f, err := os.Open(p) //nolint:gosec // a file in the configured library
	if err != nil {
		return "", err
	}
	defer func() { _ = f.Close() }()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}
