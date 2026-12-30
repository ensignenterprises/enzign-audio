//go:build !windows

package privatedir

// restrict has nothing to add: the folder's mode does this, and an existing
// folder keeps the one it was given.
func restrict(string) error { return nil }
