//go:build smoke

package updater

// Repository is the registry that tests/deploy/updater.sh runs, as this
// machine's Docker reaches it.
const Repository = "localhost:15000/enzign-archive"

const (
	registryBase   = "http://registry:5000" // as the updater's container reaches it
	registryTokens = false
)
