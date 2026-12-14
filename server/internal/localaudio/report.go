package localaudio

import (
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

// suggestRoots proposes one root per top-level folder of each Local Audio
// root, by the kind most of its files have. A root Local Audio was told is
// spoken stays spoken as a whole.
func suggestRoots(snap *snapshot, mounts []Mount) []RootSuggestion {
	type key struct{ root, folder string }
	counts := map[key]map[string]int{}
	for _, a := range snap.Assets {
		if a.MediaKind != "music" && a.MediaKind != "spoken" {
			continue
		}
		folder, _, nested := strings.Cut(a.RelPath, "/")
		if !nested {
			folder = ""
		}
		k := key{a.RootID, folder}
		if counts[k] == nil {
			counts[k] = map[string]int{}
		}
		counts[k][a.MediaKind]++
	}
	var out []RootSuggestion
	for _, r := range snap.Roots {
		base := mapPath(r.Path, mounts)
		if r.Kind == "spoken" || r.Kind == "music" {
			n := 0
			for k, c := range counts {
				if k.root == r.ID {
					n += c["music"] + c["spoken"]
				}
			}
			if n > 0 {
				out = append(out, RootSuggestion{Kind: r.Kind, Path: base, Files: n})
			}
			continue
		}
		for k, c := range counts {
			if k.root != r.ID {
				continue
			}
			kind := "music"
			if c["spoken"] > c["music"] {
				kind = "spoken"
			}
			// Map the whole folder path, so a mount for this folder wins.
			out = append(out, RootSuggestion{Kind: kind, Path: mapPath(path.Join(r.Path, k.folder), mounts), Files: c["music"] + c["spoken"]})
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
