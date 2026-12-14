// Package buildinfo holds values stamped into the binary at build time.
package buildinfo

// Name is the product name reported to apps.
const Name = "Enzign Archive"

// Version is set at build time with
// -ldflags "-X github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo.Version=1.2.3".
var Version = "dev"
