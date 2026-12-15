package main

import (
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/app"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/db"
)

const (
	healthPath        = "/api/v1/system/health"
	deviceListPath    = "/api/v1/devices"
	devicePairingPath = deviceListPath + "/pairings"
	deviceRedeemPath  = devicePairingPath + "/redeem"
)

type authorizationTransport struct {
	*http.Transport
	credential string
}

func (a authorizationTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	if a.credential != "" {
		r = r.Clone(r.Context())
		r.Header.Set("Authorization", "Bearer "+a.credential)
	}
	return a.Transport.RoundTrip(r)
}

var errPinMismatch = errors.New("LAN public key pin mismatch")

func pinnedLANClient(t *testing.T, origin, pin, credential string) *http.Client {
	t.Helper()
	u, err := url.Parse(origin)
	if err != nil || u.Scheme != "https" || u.Hostname() == "" {
		t.Fatal("pairing link does not contain a valid HTTPS origin")
	}
	transport := &http.Transport{
		ForceAttemptHTTP2: true,
		TLSClientConfig: &tls.Config{
			MinVersion: tls.VersionTLS12,
			// The QR pin supplies trust for the self-signed certificate.
			InsecureSkipVerify: true,
			VerifyConnection: func(cs tls.ConnectionState) error {
				leaf := cs.PeerCertificates[0]
				digest := sha256.Sum256(leaf.RawSubjectPublicKeyInfo)
				if base64.RawURLEncoding.EncodeToString(digest[:]) != pin {
					return errPinMismatch
				}
				trusted := x509.NewCertPool()
				trusted.AddCert(leaf)
				_, err := leaf.Verify(x509.VerifyOptions{DNSName: u.Hostname(), Roots: trusted})
				return err
			},
		},
	}
	t.Cleanup(transport.CloseIdleConnections)
	return &http.Client{
		Transport: authorizationTransport{Transport: transport, credential: credential},
		Timeout:   5 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
}

func readHomeQR(t *testing.T, dataDir string, args ...string) url.Values {
	t.Helper()
	out, err := admin(dataDir, append([]string{"pair", "-profile", "Owner"}, args...)...)
	if err != nil {
		t.Fatal(err)
	}
	_, after, ok := strings.Cut(out, "Pairing link: ")
	link, _, _ := strings.Cut(after, "\n")
	qr, err := url.Parse(link)
	if !ok || err != nil || qr.Scheme != "enzign-audio" || qr.Host != "pair" {
		t.Fatal("CLI did not print a home pairing link")
	}
	q := qr.Query()
	if q.Get("addr") == "" || q.Get("pin") == "" || q.Get("id") == "" || q.Get("code") == "" {
		t.Fatal("home pairing link is incomplete")
	}
	return q
}

func redeemLAN(t *testing.T, client *http.Client, pairing url.Values, want int) apigen.PairedDevice {
	t.Helper()
	id := pairing.Get("id")
	body, err := json.Marshal(apigen.RedeemPairingRequest{PairingId: &id, Code: pairing.Get("code"), DeviceName: "Test Phone"})
	if err != nil {
		t.Fatal(err)
	}
	resp := lanRequest(t, client, http.MethodPost, pairing.Get("addr")+deviceRedeemPath, string(body), want)
	defer func() { _ = resp.Body.Close() }()
	var result apigen.PairedDevice
	if want == http.StatusOK {
		if err := json.NewDecoder(resp.Body).Decode(&result); err != nil {
			t.Fatal(err)
		}
		if result.Lan == nil || result.Lan.Address != pairing.Get("addr") || result.Lan.Pin != pairing.Get("pin") ||
			result.Lan.Credential == "" || result.ServerAddress != result.Lan.Address || result.DeviceId == "" {
			t.Fatal("home pairing did not return its connection information")
		}
	}
	return result
}

func lanRequest(t *testing.T, client *http.Client, method, addr, body string, want int) *http.Response {
	t.Helper()
	req, err := http.NewRequestWithContext(t.Context(), method, addr, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	if resp.StatusCode != want {
		_ = resp.Body.Close()
		t.Fatalf("%s %s returned %d, want %d", method, req.URL.Path, resp.StatusCode, want)
	}
	return resp
}

func serveTestLAN(t *testing.T, dataDir string, enabled bool) (origin string, stop func()) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := ln.Addr().(*net.TCPAddr).AddrPort()
	socket, err := listen("unix", adminSocket(dataDir))
	if err != nil {
		_ = ln.Close()
		t.Fatal(err)
	}
	database, err := db.Open(filepath.Join(dataDir, "enzign-audio.db"))
	if err != nil {
		_ = ln.Close()
		_ = socket.Close()
		t.Fatal(err)
	}
	cfg := config.Defaults()
	cfg.Remote = enabled
	application, err := app.New(t.Context(), cfg, slog.New(slog.DiscardHandler), database, addr)
	if err != nil {
		_ = ln.Close()
		_ = socket.Close()
		_ = database.Close()
		t.Fatal(err)
	}
	lan := newLANServer(t.Context(), application)
	control := newServer(t.Context(), app.LocalAdmin(application))
	go func() { _ = lan.ServeTLS(ln, "", "") }()
	go func() { _ = control.Serve(socket) }()
	stopped := false
	stop = func() {
		if !stopped {
			stopped = true
			_ = lan.Close()
			_ = control.Close()
			_ = application.Close(t.Context())
			_ = database.Close()
		}
	}
	t.Cleanup(stop)
	return "https://" + addr.String(), stop
}

func TestHomePairingHTTPSAndRestart(t *testing.T) {
	// Any accidental tailcat startup fails before reaching the network.
	t.Setenv("TS_DEBUG_ADDR", "true")
	dataDir := t.TempDir()
	origin, stop := serveTestLAN(t, dataDir, false)
	qr := readHomeQR(t, dataDir) // home-only is automatic with remote access off
	if qr.Get("addr") != origin {
		t.Fatal("QR does not use the bound port")
	}
	pin := qr.Get("pin")
	wrongPin := pinnedLANClient(t, origin, "wrong pin", "")
	if resp, err := wrongPin.Get(origin + healthPath); err == nil {
		_ = resp.Body.Close()
		t.Fatal("TLS handshake accepted the wrong pin")
	} else if !errors.Is(err, errPinMismatch) {
		t.Fatalf("wrong pin should fail at certificate verification: %v", err)
	}

	unpaired := pinnedLANClient(t, origin, pin, "")
	for _, tc := range []struct{ method, path string }{
		{http.MethodGet, healthPath}, {http.MethodGet, "/api/v1/system/info"},
		{http.MethodGet, deviceListPath}, {http.MethodPost, devicePairingPath},
		{http.MethodGet, "/api/v1/library/albums"}, {http.MethodHead, "/api/v1/media/tracks/id"},
	} {
		resp := lanRequest(t, unpaired, tc.method, origin+tc.path, "", http.StatusUnauthorized)
		if resp.Header.Get("WWW-Authenticate") != "Bearer" {
			t.Error("LAN 401 lacks a bearer challenge")
		}
		_ = resp.Body.Close()
	}

	paired := redeemLAN(t, unpaired, qr, http.StatusOK)
	redeemLAN(t, unpaired, qr, http.StatusForbidden)
	wrong := base64.RawURLEncoding.EncodeToString(make([]byte, 32))
	resp := lanRequest(t, pinnedLANClient(t, origin, pin, wrong), http.MethodGet, origin+healthPath, "", http.StatusUnauthorized)
	_ = resp.Body.Close()
	device := pinnedLANClient(t, origin, pin, paired.Lan.Credential)
	resp = lanRequest(t, device, http.MethodGet, origin+deviceListPath, "", http.StatusOK)
	if resp.ProtoMajor != 1 {
		t.Errorf("LAN protocol = %s, want HTTPS with HTTP/1.1", resp.Proto)
	}
	var list apigen.DeviceList
	err := json.NewDecoder(resp.Body).Decode(&list)
	_ = resp.Body.Close()
	if err != nil || len(list.Items) != 1 || list.Items[0].Id != paired.DeviceId ||
		*list.Items[0].Status != apigen.Approved || list.Items[0].Fingerprint != nil || *paired.Status != apigen.Approved {
		t.Fatalf("admin's list after LAN pairing = %+v, error %v", list.Items, err)
	}
	if out, err := admin(dataDir, "devices"); err != nil || !strings.Contains(out, "STATUS") ||
		!strings.Contains(out, "approved") || !strings.Contains(out, "no (home only)") {
		t.Fatalf("devices = %q, %v", out, err)
	}
	if out, err := admin(dataDir, "approve", paired.DeviceId); err != nil || !strings.Contains(out, "Approved") {
		t.Fatalf("approving an approved device = %q, %v", out, err)
	}

	stop()
	origin, _ = serveTestLAN(t, dataDir, true)
	// The stored pin and credential still work. A LAN-only row must not
	// cause remote pairing or create a remote identity on restart.
	device = pinnedLANClient(t, origin, pin, paired.Lan.Credential)
	resp = lanRequest(t, device, http.MethodGet, origin+healthPath, "", http.StatusOK)
	_, _ = io.Copy(io.Discard, resp.Body)
	_ = resp.Body.Close()
	if _, err := admin(dataDir, "revoke", paired.DeviceId); err != nil {
		t.Fatal(err)
	}
	resp = lanRequest(t, device, http.MethodGet, origin+healthPath, "", http.StatusUnauthorized)
	_ = resp.Body.Close()
}
