package household

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"strings"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

const (
	secretSize       = 32
	lastSeenInterval = time.Minute
)

type credential struct {
	id        string
	profileID string
	name      string
	hash      [sha256.Size]byte
}

type deviceProof struct {
	id   string
	hash [sha256.Size]byte
}

type deviceProofKey struct{}

// Identity is an authenticated profile and its device's proof of authentication.
type Identity struct {
	apigen.Profile
	proof deviceProof
}

// WithContext attaches the device proof for a later transactional role check.
func (i Identity) WithContext(ctx context.Context) context.Context {
	return context.WithValue(ctx, deviceProofKey{}, i.proof)
}

func newCredential(profileID, name string) (credential, string, error) {
	name = strings.TrimSpace(name)
	if err := validateName(name); err != nil {
		return credential{}, "", err
	}
	var secret [secretSize]byte
	rand.Read(secret[:])
	id := rand.Text()
	token := id + "." + base64.RawURLEncoding.EncodeToString(secret[:])
	return credential{id: id, profileID: profileID, name: name, hash: sha256.Sum256([]byte(token))}, token, nil
}

// Authenticate resolves an active device credential to its current profile.
func (s *Service) Authenticate(ctx context.Context, token string) (Identity, error) {
	// The device ID is a public lookup key. The secret hash is compared
	// in Go, without involving SQL string or blob equality.
	id, secret, ok := strings.Cut(token, ".")
	if !ok || id == "" || len(id) > 64 || len(secret) != base64.RawURLEncoding.EncodedLen(secretSize) {
		return Identity{}, InvalidCredential{}
	}
	profile, storedHash, lastSeen, err := activeCredential(ctx, s.store.db, id)
	if err != nil {
		return Identity{}, err
	}
	proof := deviceProof{id: id, hash: sha256.Sum256([]byte(token))}
	if !proof.matches(storedHash) {
		return Identity{}, InvalidCredential{}
	}
	now := s.now().UTC()
	if lastSeen == nil || now.Sub(*lastSeen) >= lastSeenInterval {
		s.store.markSeen(ctx, id, now.Unix(), now.Add(-lastSeenInterval).Unix())
	}
	return Identity{Profile: profile, proof: proof}, nil
}

func (p deviceProof) matches(storedHash []byte) bool {
	return subtle.ConstantTimeCompare(p.hash[:], storedHash) == 1
}
