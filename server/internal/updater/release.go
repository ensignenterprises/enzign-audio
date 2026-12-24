// Package updater installs new versions of the server on a Docker Compose
// host (ADR 0027). It runs in its own container, because it needs the Docker
// socket and the media server must never have it.
package updater

import (
	"context"
	"errors"
	"fmt"
	"regexp"
	"strings"

	"golang.org/x/mod/semver"
)

const (
	serverTitle  = "Enzign Archive"
	updaterTitle = "Enzign Archive updater"
)

// Channel is a line of releases someone follows.
type Channel string

// The channels server-release.yml publishes.
const (
	Beta   Channel = "beta"
	Stable Channel = "stable"
)

var errNotSetUp = errors.New("updater: this install follows no channel")

// channelOf reads the channel from the name Compose gives the server's image.
// An image pinned to a version or built at home follows none.
func channelOf(image string) (Channel, error) {
	tag, ok := strings.CutPrefix(image, Repository+":")
	if c := Channel(tag); ok && (c == Beta || c == Stable) {
		return c, nil
	}
	return "", errNotSetUp
}

// identity is who must have signed a version on this channel. A stable
// signature names its version's tag, so it can't vouch for another version.
func (c Channel) identity(version string) string {
	const workflow = "https://github.com/ensignenterprises/enzign-audio/.github/workflows/server-release.yml@"
	if c == Stable {
		return workflow + "refs/tags/v" + version
	}
	return workflow + "refs/heads/main"
}

// Release is a published image. Its version and title are part of what the
// digest covers.
type Release struct {
	Digest  string
	Title   string
	Version string
}

// Ref names the release's exact content.
func (r Release) Ref() string { return Repository + "@" + r.Digest }

// Source finds published images.
type Source interface {
	Resolve(ctx context.Context, tag string) (Release, error)
}

// Verifier checks that identity signed the image.
type Verifier interface {
	Verify(ctx context.Context, ref, identity string) error
}

var errNotVerified = errors.New("updater: this image can't be trusted")

var versionPattern = regexp.MustCompile(`^\d+\.\d+\.\d+(-dev\.\d+)?$`)

// newer compares versions. A server built at home has none that compares, so
// every release is newer.
func newer(version, than string) bool {
	return semver.Compare("v"+version, "v"+than) > 0
}

// find returns the verified release behind tag.
func find(ctx context.Context, source Source, verifier Verifier, channel Channel, tag, title string) (Release, error) {
	release, err := source.Resolve(ctx, tag)
	if err != nil {
		return Release{}, err
	}
	if release.Title != title || !versionPattern.MatchString(release.Version) {
		return Release{}, fmt.Errorf("%w: it is not a version of %s", errNotVerified, title)
	}
	if err := verifier.Verify(ctx, release.Ref(), channel.identity(release.Version)); err != nil {
		return Release{}, err
	}
	return release, nil
}
