package library

import (
	"errors"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const (
	errFolderPath       serviceError = "Folder path must be an absolute path on the server"
	errFolderNotFound   serviceError = "Folder not found"
	errFolderUnreadable serviceError = "The server cannot read this folder"
	// maxFolders bounds one listing; the rest is reported as truncated.
	maxFolders = 1000
	// maxPathBytes matches the contract's limit on folder paths.
	maxPathBytes = 4096
)

// place is a folder browser starting place. Browsing never leaves the places.
type place struct {
	name string
	// path is as configured; resolved has symbolic links evaluated.
	path, resolved string
}

// RestrictFolderPicker limits folder browsing to the app-selected local root.
// Call it before serving HTTP requests.
func (s *Service) RestrictFolderPicker(root string) {
	s.places = func() []place { return []place{{name: filepath.Base(root), path: root}} }
	s.onlyConfiguredPlaces = true
}

// startPlaces returns the starting places that exist now, resolved and
// without duplicates. Drives can be mounted at any time, so it is not cached.
func (s *Service) startPlaces() []place {
	var out []place
	places := s.places()
	if !s.onlyConfiguredPlaces {
		places = append(places, managedPlaces(s.rootList())...)
	}
	for _, p := range places {
		if !filepath.IsAbs(p.path) {
			continue
		}
		p.path = filepath.Clean(p.path)
		resolved, err := filepath.EvalSymlinks(p.path)
		if err != nil {
			continue
		}
		if info, err := os.Stat(resolved); err != nil || !info.IsDir() {
			continue
		}
		if slices.ContainsFunc(out, func(o place) bool { return o.resolved == resolved }) {
			continue
		}
		p.resolved = resolved
		out = append(out, p)
	}
	return out
}

// browse lists the starting places when path is empty, or the visible
// subfolders of path. It never returns file names or contents.
func (s *Service) browse(path string) (apigen.ServerFolderList, error) {
	places := s.startPlaces()
	if path == "" {
		list := apigen.ServerFolderList{Folders: make([]apigen.ServerFolder, 0, len(places))}
		for _, p := range places {
			list.Folders = append(list.Folders, apigen.ServerFolder{Name: p.name, Path: p.resolved})
		}
		return list, nil
	}
	resolved, err := resolveFolder(places, path)
	if err != nil {
		return apigen.ServerFolderList{}, err
	}
	folders, truncated, err := subfolders(places, resolved)
	if err != nil {
		return apigen.ServerFolderList{}, err
	}
	list := apigen.ServerFolderList{Path: &resolved, Folders: folders, Truncated: truncated}
	if parent := filepath.Dir(resolved); parent != resolved && insidePlaces(places, parent, true) {
		list.Parent = &parent
	}
	return list, nil
}

// resolveFolder canonicalizes a requested folder. Paths outside the starting
// places, before or after resolving links, report not found so that the
// browser does not reveal what exists elsewhere.
func resolveFolder(places []place, path string) (string, error) {
	if path == "" || len(path) > maxPathBytes || strings.ContainsRune(path, 0) || !filepath.IsAbs(path) {
		return "", errFolderPath
	}
	clean := filepath.Clean(path)
	if !visibleInPlaces(places, clean, false) && !visibleInPlaces(places, clean, true) {
		return "", errFolderNotFound
	}
	resolved, err := filepath.EvalSymlinks(clean)
	if err != nil || !visibleInPlaces(places, resolved, true) {
		return "", errFolderNotFound
	}
	info, err := os.Stat(resolved)
	if err != nil || !info.IsDir() {
		return "", errFolderNotFound
	}
	return resolved, nil
}

func subfolders(places []place, dir string) ([]apigen.ServerFolder, bool, error) {
	f, err := os.Open(dir) //nolint:gosec // resolved inside a starting place by resolveFolder
	if err != nil {
		return nil, false, errFolderUnreadable
	}
	defer func() { _ = f.Close() }()
	if info, err := f.Stat(); err != nil || !sameUnlinkedDir(dir, info) {
		// A link swapped in after resolveFolder: report it as gone.
		return nil, false, errFolderNotFound
	}
	folders := []apigen.ServerFolder{}
	truncated := false
	for {
		entries, err := f.ReadDir(256)
		if err != nil && !errors.Is(err, io.EOF) {
			return nil, false, errFolderUnreadable
		}
		for _, entry := range entries {
			folder, ok := visibleFolder(places, dir, entry)
			if !ok {
				continue
			}
			if len(folders) == maxFolders {
				truncated = true
				break
			}
			folders = append(folders, folder)
		}
		if truncated || errors.Is(err, io.EOF) || len(entries) == 0 {
			break
		}
	}
	slices.SortFunc(folders, func(a, b apigen.ServerFolder) int {
		return strings.Compare(strings.ToLower(a.Name), strings.ToLower(b.Name))
	})
	return folders, truncated, nil
}

// visibleFolder returns a listed entry when it is a visible folder, or a link
// to one that stays inside the starting places.
func visibleFolder(places []place, dir string, entry fs.DirEntry) (apigen.ServerFolder, bool) {
	if hidden, err := isHidden(entry); err != nil || hidden {
		return apigen.ServerFolder{}, false
	}
	full := filepath.Join(dir, entry.Name())
	switch {
	case entry.IsDir():
		return apigen.ServerFolder{Name: entry.Name(), Path: full}, true
	case entry.Type()&fs.ModeSymlink != 0:
		target, err := filepath.EvalSymlinks(full)
		if err != nil || !visibleInPlaces(places, target, true) {
			return apigen.ServerFolder{}, false
		}
		if info, err := os.Stat(target); err != nil || !info.IsDir() {
			return apigen.ServerFolder{}, false
		}
		return apigen.ServerFolder{Name: entry.Name(), Path: target}, true
	default:
		return apigen.ServerFolder{}, false
	}
}

func insidePlaces(places []place, path string, resolved bool) bool {
	return slices.ContainsFunc(places, func(p place) bool {
		if resolved {
			return within(p.resolved, path)
		}
		return within(p.path, path)
	})
}

// visibleInPlaces is insidePlaces for a path with no hidden folder below the
// place, such as ~/.ssh. The listing never shows them, so typed paths must not
// reach them either.
func visibleInPlaces(places []place, path string, resolved bool) bool {
	return slices.ContainsFunc(places, func(p place) bool {
		base := p.path
		if resolved {
			base = p.resolved
		}
		if !within(base, path) {
			return false
		}
		rel, err := filepath.Rel(base, path)
		if err != nil {
			return false
		}
		for segment := range strings.SplitSeq(rel, string(filepath.Separator)) {
			if segment != "." && strings.HasPrefix(segment, ".") {
				return false
			}
		}
		return true
	})
}

// unlinkedPath reports whether no component of the absolute, clean path is
// a symbolic link.
func unlinkedPath(path string) bool {
	resolved, err := filepath.EvalSymlinks(path)
	return err == nil && resolved == path
}

// sameUnlinkedDir reports whether path still names opened without following
// a symbolic link, so a link swapped in and back out around the open is caught.
func sameUnlinkedDir(path string, opened os.FileInfo) bool {
	current, err := os.Stat(path)
	return err == nil && unlinkedPath(path) && os.SameFile(current, opened)
}

// within reports whether path is parent or below it. Both must be clean.
func within(parent, path string) bool {
	rel, err := filepath.Rel(parent, path)
	return err == nil && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)) && !filepath.IsAbs(rel)
}
