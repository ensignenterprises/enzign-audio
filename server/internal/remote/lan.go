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
	certificate *tls.Certificate
}

func (s *Service) home() lanEndpoint {
	s.homeMu.RLock()
	defer s.homeMu.RUnlock()
	return s.lan
}

// HomeAddress returns the address that phones on the home network use, or
// false while only this computer can reach the server.
func (s *Service) HomeAddress() (string, bool) {
	home := s.home()
	return home.address, home.nonLoopback
}

// MoveHome changes the advertised address while the server runs. The pin stays
// the same. New codes and pairings use the new address. Phones paired only for
// home keep looking at the old one.
func (s *Service) MoveHome(ctx context.Context, addr netip.AddrPort) error {
	_, endpoint, err := s.lanIdentity(ctx, addr)
	if err != nil {
		return err
	}
	// Open home codes lead to the old address. A new one reads the address
	// while it holds mu, so it is either in this list or for the new address.
	s.mu.Lock()
	s.homeMu.Lock()
	s.lan = endpoint
	s.homeMu.Unlock()
	var codes []*session
	for sess := range s.sessions {
		if sess.lanID != "" {
			codes = append(codes, sess)
		}
	}
	s.mu.Unlock()
	for _, sess := range codes {
		s.endSession(sess)
	}
	s.log.Info("the home address changed")
	return nil
}

// HomeMoved reports whether a device paired only for home use looks for the
// server at another address than the current one.
func (s *Service) HomeMoved(ctx context.Context) (bool, error) {
	home := s.home()
	if !home.nonLoopback {
		return false, nil
	}
	return s.store.homeMoved(ctx, home.address)
}

// HomeMoveSeen ends HomeMoved for the devices that caused it.
func (s *Service) HomeMoveSeen(ctx context.Context) error {
	return s.store.forgetOldHomes(ctx, s.home().address)
}

// NoteHome assumes that devices paired by an older server version, which kept
// no address, know the current one.
func (s *Service) NoteHome(ctx context.Context) error {
	home := s.home()
	if !home.nonLoopback {
		return nil
	}
	return s.store.noteHome(ctx, home.address)
}

// EnableLAN loads the server's TLS identity and sets the advertised address.
// Call it before serving requests. The pin stays stable if the IP changes.
func (s *Service) EnableLAN(ctx context.Context, addr netip.AddrPort) (*tls.Config, error) {
	config, endpoint, err := s.lanIdentity(ctx, addr)
	if err != nil {
		return nil, err
	}
	s.homeMu.Lock()
	s.lan = endpoint
	s.homeMu.Unlock()
	// The certificate names the address, so it changes along with it. Go asks
	// for it on every connection only if the config holds none itself.
	config.Certificates = nil
	config.GetCertificate = func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return s.home().certificate, nil }
	return config, nil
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
	certificate := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}
	endpoint := lanEndpoint{
		address:     "https://" + addr.String(),
		pin:         base64.RawURLEncoding.EncodeToString(pin[:]),
		nonLoopback: !addr.Addr().IsLoopback(),
		certificate: &certificate,
	}
	return &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{certificate},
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
