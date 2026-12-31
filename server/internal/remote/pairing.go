package remote

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base32"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"sync"
	"time"

	"tailscale.com/types/key"

	"github.com/tailscale/tailcat"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

const (
	// PairingTTL is how long a pairing code stays valid by default (ADR 0006).
	PairingTTL = 5 * time.Minute
	// MaxRemotePairingTTL caps a tailcat code's lifetime (ADR 0015).
	MaxRemotePairingTTL = 24 * time.Hour
	// maxPairings caps active codes across both transports.
	maxPairings = 3
	// maxCodeFailures closes a pairing address after this many wrong codes.
	maxCodeFailures = 5
	// pairingGrace keeps a used or locked pairing address up while its last
	// response reaches the app.
	pairingGrace = 10 * time.Second
	// RedeemPath is the only path a pairing address serves.
	RedeemPath = "/api/v1/devices/pairings/redeem"
)

// Pairing is a single-use code and the pairing-only address that accepts it.
type Pairing struct {
	Link      string
	Address   string
	HomeOnly  bool
	Code      string
	ExpiresAt time.Time
}

// PairedDevice is what an app learns when it redeems a code.
type PairedDevice struct {
	Device
	ServerAddress string
	LAN           *apigen.LANConnection
}

// session is one active pairing code and, for remote pairing, its tailcat node.
type session struct {
	lanID     string // only set for home-only codes on the shared HTTPS listener
	address   string // where a home-only code leads
	code      string
	profileID string
	expires   time.Time

	mu       sync.Mutex
	used     bool
	closed   bool
	failures int
	ending   bool // an end is scheduled after the grace period
	expiry   *time.Timer
	ts       *tailcat.Server
	http     *http.Server
}

// CreatePairing opens a pairing for profileName, valid for validFor (zero
// means PairingTTL). Home-only pairings use the HTTPS listener and leave
// remote access alone; their devices are approved on redemption. A device
// paired over tailcat waits for approval, so its code may last up to
// MaxRemotePairingTTL. It requires an admin.
func (s *Service) CreatePairing(ctx context.Context, profileName string, homeOnly bool, validFor time.Duration) (Pairing, error) {
	return s.createPairing(ctx, homeOnly, validFor, func() (string, error) { return s.profiles.FindByName(ctx, profileName) })
}

// CreatePairingFor is CreatePairing for a profile ID.
func (s *Service) CreatePairingFor(ctx context.Context, profileID string, homeOnly bool, validFor time.Duration) (Pairing, error) {
	return s.createPairing(ctx, homeOnly, validFor, func() (string, error) {
		_, err := s.profiles.IsAdmin(ctx, profileID) // fails if there is no such profile
		return profileID, err
	})
}

func (s *Service) createPairing(ctx context.Context, homeOnly bool, validFor time.Duration, profile func() (string, error)) (Pairing, error) {
	if err := requireAdmin(ctx); err != nil {
		return Pairing{}, err
	}
	homeOnly = homeOnly || !s.enabled()
	switch {
	case validFor == 0:
		validFor = PairingTTL
	case homeOnly && validFor != PairingTTL, validFor < PairingTTL, validFor > MaxRemotePairingTTL:
		return Pairing{}, ErrInvalidLifetime
	}
	if homeOnly && s.home().address == "" {
		return Pairing{}, ErrLANUnavailable
	}
	profileID, err := profile()
	if err != nil {
		return Pairing{}, err
	}
	sess := &session{code: newCode(), profileID: profileID, expires: time.Now().Add(validFor)}
	if homeOnly {
		sess.lanID = rand.Text()
	}
	home := s.home()
	if homeOnly {
		sess.address = home.address
	}
	s.mu.Lock()
	if len(s.sessions) >= maxPairings {
		s.dropUnreachableLocked(home.address)
	}
	switch {
	case s.closed:
		s.mu.Unlock()
		return Pairing{}, errClosed
	case len(s.sessions) >= maxPairings:
		s.mu.Unlock()
		return Pairing{}, ErrTooManyPairings
	}
	s.sessions[sess] = struct{}{}
	api := s.handler
	s.mu.Unlock()

	addr := home.address
	if !homeOnly {
		addr, err = s.startSession(ctx, sess, api)
	}
	if err == nil {
		err = ctx.Err() // the request was canceled, e.g. its device revoked
	}
	if err != nil {
		s.endSession(sess)
		return Pairing{}, err
	}
	sess.mu.Lock()
	if sess.closed { // the settings changed meanwhile
		sess.mu.Unlock()
		return Pairing{}, errClosed
	}
	sess.expiry = time.AfterFunc(time.Until(sess.expires), func() { s.expireSession(sess) })
	sess.mu.Unlock()
	s.log.Info("pairing code created", "profile", profileID, "expires", sess.expires)
	link := url.Values{"addr": {addr}, "code": {sess.code}}
	if homeOnly {
		link.Set("id", sess.lanID)
		link.Set("pin", home.pin)
	}
	return Pairing{
		Link:      "enzign-audio://pair?" + link.Encode(),
		Address:   addr,
		HomeOnly:  homeOnly,
		Code:      sess.code,
		ExpiresAt: sess.expires,
	}, nil
}

// dropUnreachableLocked makes room by ending the home codes that lead to an
// address the server no longer has. The caller holds mu.
func (s *Service) dropUnreachableLocked(now string) {
	for sess := range s.sessions {
		if sess.lanID != "" && sess.address != now {
			delete(s.sessions, sess)
			sess.close()
		}
	}
}

// startSession starts the main node, then sess's own tailcat node.
func (s *Service) startSession(ctx context.Context, sess *session, api http.Handler) (string, error) {
	n, err := s.ensureNode(ctx)
	if err != nil {
		return "", err
	}
	// A fresh key per code, in the main node's region so no relay is probed.
	ts := &tailcat.Server{Region: n.region, Logf: s.tailcatLogf()}
	ln, err := ts.Listen(ctx, "tcp", ":80")
	if err != nil {
		_ = ts.Close()
		return "", fmt.Errorf("%w: %w", ErrUnavailable, err)
	}
	srv := &http.Server{
		Handler:           pairingHandler(sess, ts, api),
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       30 * time.Second,
		BaseContext:       func(net.Listener) context.Context { return s.life },
	}
	sess.mu.Lock()
	if sess.closed {
		sess.mu.Unlock()
		_ = ts.Close()
		return "", errClosed
	}
	sess.ts, sess.http = ts, srv
	sess.mu.Unlock()
	go func() { _ = srv.Serve(ln) }()
	return string(ts.TailcatAddr()), nil
}

type pairingContext struct{}

type pairingRequest struct {
	sess *session
	key  key.NodePublic
}

// pairingHandler passes only the redeem operation to the API, tagged with
// the session and the caller's tailcat key.
func pairingHandler(sess *session, ts *tailcat.Server, api http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		k, ok := ts.PeerKey(addrOf(r.RemoteAddr))
		if r.URL.Path != RedeemPath || !ok {
			httpx.WriteProblem(w, httpx.NewProblem(http.StatusNotFound, "", ""))
			return
		}
		w.Header().Set("Cache-Control", "private, no-store")
		ctx := context.WithValue(r.Context(), pairingContext{}, pairingRequest{sess: sess, key: k})
		api.ServeHTTP(w, r.WithContext(ctx))
	})
}

func addrOf(remote string) net.Addr {
	a, err := net.ResolveTCPAddr("tcp", remote)
	if err != nil {
		return nil
	}
	return a
}

// Redeem binds a device to the code's profile. Its first correct use
// consumes the code and returns the credentials for the enabled transports.
// A device redeeming over tailcat waits for an admin's approval.
func (s *Service) Redeem(ctx context.Context, code, deviceName, pairingID string) (PairedDevice, error) {
	pr, ok := ctx.Value(pairingContext{}).(pairingRequest)
	if !ok {
		return PairedDevice{}, ErrNotPairingAddress
	}
	if pr.sess == nil {
		pr.sess = s.lanSession(pairingID)
		if pr.sess == nil {
			return PairedDevice{}, ErrInvalidCode
		}
	}
	name, ok := normalizeDeviceName(deviceName)
	if !ok {
		return PairedDevice{}, ErrInvalidDeviceName
	}
	consumed := pr.sess.consume(code)
	if consumed || pr.sess.lockedOut() {
		if pr.sess.lanID != "" {
			s.endSession(pr.sess)
		} else {
			s.endSessionSoon(pr.sess)
		}
	}
	if !consumed {
		return PairedDevice{}, ErrInvalidCode
	}

	home := s.home()
	address := home.address
	if !pr.key.IsZero() {
		n := s.currentNode()
		if n == nil {
			return PairedDevice{}, errClosed
		}
		address = n.addr
	}
	var lan *apigen.LANConnection
	var digest []byte
	if pr.sess.lanID != "" || home.nonLoopback {
		lan, digest = home.newCredential()
	}
	knows := ""
	if pr.key.IsZero() {
		knows = home.address
	}
	dev, err := s.store.insertDevice(ctx, pr.sess.profileID, pr.key, name, digest, pr.sess.lanID != "", knows)
	if errors.Is(err, ErrProfileNotFound) {
		return PairedDevice{}, ErrInvalidCode // the code's profile was deleted
	}
	if err != nil {
		return PairedDevice{}, err
	}
	s.log.Info("device paired", "device", dev.ID, "profile", dev.ProfileID, "approved", dev.Approved)
	return PairedDevice{Device: dev, ServerAddress: address, LAN: lan}, nil
}

func (s *Service) lanSession(id string) *session {
	if id == "" {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for sess := range s.sessions {
		if sess.lanID == id {
			return sess
		}
	}
	return nil
}

// consume reports whether code is this session's unused, unexpired code,
// and marks it used if so.
func (sess *session) consume(code string) bool {
	sess.mu.Lock()
	defer sess.mu.Unlock()
	if sess.used || sess.closed || time.Now().After(sess.expires) {
		return false
	}
	if subtle.ConstantTimeCompare([]byte(code), []byte(sess.code)) != 1 {
		sess.failures++
		if sess.failures >= maxCodeFailures {
			sess.used = true
		}
		return false
	}
	sess.used = true
	return true
}

func (sess *session) lockedOut() bool {
	sess.mu.Lock()
	defer sess.mu.Unlock()
	return sess.failures >= maxCodeFailures
}

// expireSession ends sess at its expiry unless its code was already used
// up. Using it up (consume) and the grace-period end that follows happen in
// the redeeming request, which must still get its response out.
func (s *Service) expireSession(sess *session) {
	sess.mu.Lock()
	used := sess.used
	sess.mu.Unlock()
	if !used {
		s.endSession(sess)
	}
}

// endSessionSoon ends sess after the grace period, once.
func (s *Service) endSessionSoon(sess *session) {
	sess.mu.Lock()
	defer sess.mu.Unlock()
	if sess.ending || sess.closed {
		return
	}
	sess.ending = true
	time.AfterFunc(pairingGrace, func() { s.endSession(sess) })
}

// endSession forgets sess and stops its node. It is safe to call twice.
func (s *Service) endSession(sess *session) {
	s.mu.Lock()
	delete(s.sessions, sess)
	s.mu.Unlock()
	sess.close()
}

func (sess *session) close() {
	sess.mu.Lock()
	if sess.closed {
		sess.mu.Unlock()
		return
	}
	sess.closed = true
	ts, srv := sess.ts, sess.http
	if sess.expiry != nil {
		sess.expiry.Stop()
	}
	sess.mu.Unlock()
	if srv != nil {
		_ = srv.Close()
	}
	if ts != nil {
		_ = ts.Close()
	}
}

// newCode returns 128 random bits as 26 base32 characters.
func newCode() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	return base32.StdEncoding.WithPadding(base32.NoPadding).EncodeToString(b)
}
