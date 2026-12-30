//go:build !windows

package privatedir

import "os"

func create(path string) error { return os.Mkdir(path, 0o700) }

// renew has nothing to add: an existing folder keeps the mode it was given.
func renew(string) error { return nil }
