package localaudio

import (
	"cmp"
	"encoding/csv"
	"errors"
	"fmt"
	"io"
	"os"
	"path"
	"sort"
	"strings"
)

// RootSuggestion is a library folder derived from how Local Audio
// classified its files: Kind is music or spoken.
type RootSuggestion struct {
	Kind  string
	Path  string
	Files int
}

// Line is the folder as an ENZIGN_AUDIO_LIBRARY line.
func (r RootSuggestion) Line() string { return r.Kind + "=" + r.Path }

// suggestRoots proposes library folders from how Local Audio classified its
// files. Each Local Audio root, or a folder inside it that has its own
// mount, becomes one folder when all its files share a kind (or Local Audio
// was told its kind), and is split by top-level folder only when kinds mix.
func suggestRoots(snap *snapshot, mounts []Mount) []RootSuggestion {
	type unit struct {
		fixed   string
		folders map[string]map[string]int // folder -> kind -> files
	}
	units := map[string]*unit{}
	roots := map[string]root{}
	for _, r := range snap.Roots {
		roots[r.ID] = r
	}
	for _, a := range snap.Assets {
		r, ok := roots[a.RootID]
		if !ok || (a.MediaKind != "music" && a.MediaKind != "spoken") {
			continue
		}
		full := path.Join(r.Path, a.RelPath)
		base := path.Clean(r.Path)
		for _, m := range mounts {
			if from := path.Clean(m.From); len(from) > len(base) && strings.HasPrefix(full, from+"/") {
				base = from
			}
		}
		kind, fixed := a.MediaKind, ""
		if r.Kind == "music" || r.Kind == "spoken" {
			kind, fixed = r.Kind, r.Kind
		}
		folder, _, nested := strings.Cut(strings.TrimPrefix(full, base+"/"), "/")
		if !nested {
			folder = ""
		}
		u := units[base]
		if u == nil {
			u = &unit{fixed: fixed, folders: map[string]map[string]int{}}
			units[base] = u
		}
		if u.folders[folder] == nil {
			u.folders[folder] = map[string]int{}
		}
		u.folders[folder][kind]++
	}
	var out []RootSuggestion
	for base, u := range units {
		kinds := map[string]int{}
		byFolder := map[string]string{}
		total := 0
		for folder, c := range u.folders {
			kind := "music"
			if c["spoken"] > c["music"] {
				kind = "spoken"
			}
			byFolder[folder] = kind
			kinds[kind] += c["music"] + c["spoken"]
			total += c["music"] + c["spoken"]
		}
		if u.fixed != "" || len(kinds) == 1 {
			kind := u.fixed
			for k := range kinds {
				kind = cmp.Or(kind, k)
			}
			out = append(out, RootSuggestion{Kind: kind, Path: mapPath(base, mounts), Files: total})
			continue
		}
		for folder, kind := range byFolder {
			c := u.folders[folder]
			out = append(out, RootSuggestion{Kind: kind, Path: mapPath(path.Join(base, folder), mounts), Files: c["music"] + c["spoken"]})
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Path < out[j].Path })
	return out
}

// WriteSummary prints the plan to the owner's terminal: account names,
// counts and suggested library folders. Titles and file paths go only to
// the private report file. It is never logged.
func WriteSummary(w io.Writer, p Plan) error {
	b := &strings.Builder{}
	fmt.Fprintf(b, "Local Audio accounts (%d):\n", len(p.Accounts))
	for _, a := range p.Accounts {
		role, picked := "member", ""
		if a.Admin {
			role = "admin"
		}
		for _, person := range p.People {
			if person.Account.ID == a.ID {
				picked = "  -> carried over"
			}
		}
		fmt.Fprintf(b, "  %s (%s)%s\n", a.Name, role, picked)
	}
	fmt.Fprintf(b, "\nFiles matched: %d of %d (path %d, content %d, tags %d)\n", p.Files[ByPath]+p.Files[ByContent]+p.Files[ByTags],
		p.FileCount, p.Files[ByPath], p.Files[ByContent], p.Files[ByTags])
	for _, person := range p.People {
		items := 0
		for _, pl := range person.Playlists {
			items += len(pl.Items)
		}
		fmt.Fprintf(b, "\n%s: %d favorites, %d playlists (%d items), %d progress, %d bookmarks, %d recents\n",
			person.Account.Name, len(person.Favorites), len(person.Playlists), items, len(person.Progress), len(person.Bookmarks), len(person.Recents))
	}
	fmt.Fprintf(b, "\nNot carried over: %d items (see unmatched.csv)\n", len(p.Unmatched))
	if len(p.Roots) > 0 {
		b.WriteString("\nLibrary folders, from how Local Audio sorted your files (ENZIGN_AUDIO_LIBRARY):\n")
		for _, r := range p.Roots {
			fmt.Fprintf(b, "  %s   (%d files)\n", r.Line(), r.Files)
		}
	}
	_, err := io.WriteString(w, b.String())
	return err
}

// WriteUnmatched writes the unmatched items as CSV, readable only by the
// server's user because it holds titles and paths.
func WriteUnmatched(path string, items []Unmatched) (retErr error) {
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0o600) //nolint:gosec // our own work directory
	if err != nil {
		return err
	}
	defer func() { retErr = errors.Join(retErr, f.Close()) }()
	w := csv.NewWriter(f)
	_ = w.Write([]string{"person", "what", "kind", "local_audio_id", "root", "path", "title", "reason"})
	for _, u := range items {
		_ = w.Write([]string{cell(u.Person), cell(u.What), u.MediaKind, u.MediaID, cell(u.Root), cell(u.RelPath), cell(u.Title), u.Reason})
	}
	w.Flush()
	return w.Error()
}

// cell keeps a spreadsheet from reading a tag or name as a formula.
func cell(s string) string {
	if s != "" && strings.ContainsRune("=+-@\t\r", rune(s[0])) {
		return "'" + s
	}
	return s
}
