package updater

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"runtime"
	"strings"
	"time"
)

const (
	indexTypes    = "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json"
	manifestTypes = "application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json"
	// maxDocument is far above any manifest or image configuration.
	maxDocument = 4 << 20
)

// Registry reads public images from an OCI registry without an account. It
// checks each document against the digest that named it, so whoever trusts the
// first digest can trust the version read from the last document.
type Registry struct {
	client *http.Client
	base   string // such as https://ghcr.io
	name   string // such as ensignenterprises/enzign-archive
	tokens bool   // whether even public images need a token
}

// NewRegistry reads images of Repository.
func NewRegistry() *Registry {
	_, name, _ := strings.Cut(Repository, "/")
	return &Registry{client: &http.Client{Timeout: 30 * time.Second}, base: registryBase, name: name, tokens: registryTokens}
}

type descriptor struct {
	Digest   string `json:"digest"`
	Platform struct {
		OS           string `json:"os"`
		Architecture string `json:"architecture"`
	} `json:"platform"`
}

// Resolve reads which image tag names now, and its version.
func (r *Registry) Resolve(ctx context.Context, tag string) (Release, error) {
	token, err := r.token(ctx)
	if err != nil {
		return Release{}, err
	}
	raw, err := r.get(ctx, token, "manifests/"+tag, indexTypes+", "+manifestTypes)
	if err != nil {
		return Release{}, err
	}
	sum := sha256.Sum256(raw)
	release := Release{Digest: "sha256:" + hex.EncodeToString(sum[:])}

	// The tag names a list with an image for each kind of machine, or one image.
	var top struct {
		Manifests []descriptor `json:"manifests"`
		Config    descriptor   `json:"config"`
	}
	if err := json.Unmarshal(raw, &top); err != nil {
		return Release{}, fmt.Errorf("read image index: %w", err)
	}
	if top.Config.Digest == "" {
		var platform string
		for _, m := range top.Manifests {
			if m.Platform.OS == "linux" && m.Platform.Architecture == runtime.GOARCH {
				platform = m.Digest
			}
		}
		if platform == "" {
			return Release{}, fmt.Errorf("no image for linux/%s", runtime.GOARCH)
		}
		if err := r.follow(ctx, token, "manifests/", platform, manifestTypes, &top); err != nil {
			return Release{}, err
		}
	}
	var image struct {
		Config struct {
			Labels map[string]string `json:"Labels"`
		} `json:"config"`
	}
	if err := r.follow(ctx, token, "blobs/", top.Config.Digest, "", &image); err != nil {
		return Release{}, err
	}
	release.Title = image.Config.Labels[titleLabel]
	release.Version = image.Config.Labels[versionLabel]
	return release, nil
}

// follow reads a document by its digest and makes sure it matches.
func (r *Registry) follow(ctx context.Context, token, kind, digest, accept string, into any) error {
	want, ok := strings.CutPrefix(digest, "sha256:")
	if raw, err := hex.DecodeString(want); !ok || err != nil || len(raw) != sha256.Size {
		return errors.New("image names a document by an unknown kind of digest")
	}
	raw, err := r.get(ctx, token, kind+digest, accept)
	if err != nil {
		return err
	}
	if sum := sha256.Sum256(raw); hex.EncodeToString(sum[:]) != want {
		return errors.New("the registry sent a document that doesn't match its digest")
	}
	return json.Unmarshal(raw, into)
}

func (r *Registry) token(ctx context.Context) (string, error) {
	if !r.tokens {
		return "", nil
	}
	query := url.Values{"scope": {"repository:" + r.name + ":pull"}}
	raw, err := r.fetch(ctx, "", r.base+"/token?"+query.Encode(), "")
	if err != nil {
		return "", err
	}
	var answer struct {
		Token string `json:"token"`
	}
	err = json.Unmarshal(raw, &answer)
	return answer.Token, err
}

func (r *Registry) get(ctx context.Context, token, path, accept string) ([]byte, error) {
	return r.fetch(ctx, token, r.base+"/v2/"+r.name+"/"+path, accept)
}

func (r *Registry) fetch(ctx context.Context, token, address, accept string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, address, nil)
	if err != nil {
		return nil, err
	}
	// Go drops this header when the registry redirects to its storage host.
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	if accept != "" {
		req.Header.Set("Accept", accept)
	}
	resp, err := r.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("registry answered %s", resp.Status)
	}
	raw, err := io.ReadAll(io.LimitReader(resp.Body, maxDocument+1))
	if err == nil && len(raw) > maxDocument {
		err = errors.New("registry sent too much")
	}
	return raw, err
}
