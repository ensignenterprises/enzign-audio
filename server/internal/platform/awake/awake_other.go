//go:build !windows

package awake

// Supported says whether Keep does anything on this system.
const Supported = false

// Keep does nothing here.
func Keep(bool) {}
