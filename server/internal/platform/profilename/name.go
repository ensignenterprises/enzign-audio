// Package profilename validates display names shared by config and profiles.
package profilename

import (
	"strings"
	"unicode/utf8"
)

// Normalize trims a profile name and reports whether it can be stored.
func Normalize(name string) (string, bool) {
	name = strings.TrimSpace(name)
	return name, name != "" && utf8.ValidString(name) &&
		utf8.RuneCountInString(name) <= 64 && !strings.ContainsRune(name, 0)
}
