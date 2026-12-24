//go:build !smoke

package updater

// Repository holds the server's images, and the updater's under tags that
// start with "updater-".
const Repository = "ghcr.io/ensignenterprises/enzign-archive"

const (
	registryBase   = "https://ghcr.io"
	registryTokens = true
)
