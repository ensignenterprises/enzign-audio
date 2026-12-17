package remote

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"math/big"
	"net"
	"net/http"
	"net/netip"
	"strings"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
)

type lanEndpoint struct {
	address     string
	pin         string
	nonLoopback bool
}

// EnableLAN loads the server's TLS identity and sets the advertised address.
// Call it before serving requests. The pin stays stable if the IP changes.
func (s *Service) EnableLAN(ctx context.Context, addr netip.AddrPort) (*tls.Config, error) {
	config, endpoint, err := s.lanIdentity(ctx, addr)
	if err == nil {
		s.lan = endpoint
	}
	return config, err
}

func (s *Service) lanIdentity(ctx context.Context, addr netip.AddrPort) (*tls.Config, lanEndpoint, error) {
	k, err := s.store.lanKey(ctx)
	if err != nil {
		return nil, lanEndpoint{}, err
	}
	spki, err := x509.MarshalPKIXPublicKey(&k.PublicKey)
	if err != nil {
		return nil, lanEndpoint{}, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		return nil, lanEndpoint{}, err
	}
	now := time.Now()
	leaf := &x509.Certificate{
		Subject:      pkix.Name{CommonName: "Enzign Audio"},
		SerialNumber: serial.Add(serial, big.NewInt(1)),
		NotBefore:    now.Add(-5 * time.Minute),
		NotAfter:     now.AddDate(10, 0, 0),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		IPAddresses:  []net.IP{addr.Addr().AsSlice()},
	}
	der, err := x509.CreateCertificate(rand.Reader, leaf, leaf, &k.PublicKey, k)
	if err != nil {
		return nil, lanEndpoint{}, err
	}
	pin := sha256.Sum256(spki)
	endpoint := lanEndpoint{
		address:     "https://" + addr.String(),
		pin:         base64.RawURLEncoding.EncodeToString(pin[:]),
		nonLoopback: !addr.Addr().IsLoopback(),
	}
	return &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: k}},
	}, endpoint, nil
}

const credentialSize = 32

func (lan lanEndpoint) newCredential() (*apigen.LANConnection, []byte) {
	var raw [credentialSize]byte
	_, _ = rand.Read(raw[:])
	digest := sha256.Sum256(raw[:])
	return &apigen.LANConnection{
		Address: lan.address, Pin: lan.pin, Credential: base64.RawURLEncoding.EncodeToString(raw[:]),
	}, digest[:]
}

// LANHandler serves the pairing-code exchange over HTTPS and requires a
// device credential for every other request.
func (s *Service) LANHandler(api http.Handler) http.Handler {
	ordinary := s.authenticate(api, s.lanDevice, "Bearer")
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "private, no-store")
		if r.Method == http.MethodPost && r.URL.Path == RedeemPath {
			api.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), pairingContext{}, pairingRequest{})))
			return
		}
		ordinary.ServeHTTP(w, r)
	})
}

func (s *Service) lanDevice(r *http.Request) (Device, error) {
	values := r.Header.Values("Authorization")
	if len(values) != 1 {
		return Device{}, ErrDeviceNotFound
	}
	scheme, value, ok := strings.Cut(values[0], " ")
	value = strings.TrimLeft(value, " ")
	if !ok || !strings.EqualFold(scheme, "Bearer") || len(value) != base64.RawURLEncoding.EncodedLen(credentialSize) {
		return Device{}, ErrDeviceNotFound
	}
	var raw [credentialSize]byte
	if n, err := base64.RawURLEncoding.Strict().Decode(raw[:], []byte(value)); err != nil || n != credentialSize {
		return Device{}, ErrDeviceNotFound
	}
	return s.store.deviceByDigest(r.Context(), sha256.Sum256(raw[:]))
}
