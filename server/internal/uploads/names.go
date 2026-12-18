package uploads

import (
	"path"
	"path/filepath"
	"strings"
	"unicode"
	"unicode/utf8"
)

const (
	maxFileName   = 200
	maxFolderPart = 100
	maxFolderPath = 400
	maxFolders    = 8
)

// windowsReserved names cannot be files on Windows, whatever the extension.
var windowsReserved = map[string]bool{
	"con": true, "prn": true, "aux": true, "nul": true,
	"com1": true, "com2": true, "com3": true, "com4": true, "com5": true, "com6": true, "com7": true, "com8": true, "com9": true,
	"lpt1": true, "lpt2": true, "lpt3": true, "lpt4": true, "lpt5": true, "lpt6": true, "lpt7": true, "lpt8": true, "lpt9": true,
}

// safeName reports whether name can be one file or folder name on every
// server platform without leaving its folder or hiding from the scanner.
func safeName(name string, limit int) bool {
	if name == "" || len(name) > limit || !utf8.ValidString(name) || name != strings.TrimSpace(name) ||
		strings.HasPrefix(name, ".") || strings.HasSuffix(name, ".") || strings.ContainsAny(name, `/\:*?"<>|`) {
		return false
	}
	for _, r := range name {
		if unicode.IsControl(r) || r == utf8.RuneError {
			return false
		}
	}
	base, _, _ := strings.Cut(name, ".")
	return !windowsReserved[strings.ToLower(base)]
}

// folderParts splits an optional folder such as "Uploads/Artist" into safe
// names. An empty folder means the library folder itself.
func folderParts(folder string) ([]string, bool) {
	if folder == "" {
		return nil, true
	}
	if len(folder) > maxFolderPath {
		return nil, false
	}
	parts := strings.Split(folder, "/")
	if len(parts) > maxFolders {
		return nil, false
	}
	for _, p := range parts {
		if !safeName(p, maxFolderPart) {
			return nil, false
		}
	}
	return parts, true
}

// extension returns a file name's lowercase extension, such as ".mp3".
func extension(name string) string { return strings.ToLower(path.Ext(name)) }

// folderName is a library folder's own name, without the rest of its path.
func folderName(dir string) string {
	name := filepath.Base(dir[len(filepath.VolumeName(dir)):])
	if name == "." || name == string(filepath.Separator) {
		return "Library"
	}
	return name
}
