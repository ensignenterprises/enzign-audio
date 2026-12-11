package remote

import (
	"context"
	"crypto/tls"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"testing"

	"tailscale.com/derp/derpserver"
	"tailscale.com/envknob"
	"tailscale.com/net/netcheck"
	"tailscale.com/net/stun"
	"tailscale.com/syncs"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// TestMain keeps tailcat off the internet, as tailcat's own tests do:
// IN_TS_TEST skips magicsock's external probes, and the hook replaces
// captive-portal detection, which would fetch public endpoints.
func TestMain(m *testing.M) {
	envknob.Setenv("IN_TS_TEST", "true")
	netcheck.HookStartCaptivePortalDetection.SetForTest(func(context.Context, *netcheck.Client, *tailcfg.DERPMap, tailcfg.DERPRegionID, func(bool)) (<-chan struct{}, func()) {
		return syncs.ClosedChan(), func() {}
	})
	os.Exit(m.Run())
}

// startRelay runs a DERP relay (self-signed TLS) and STUN on loopback, so
// tests never touch Tailscale's public relays (AGENTS.md).
func startRelay(t *testing.T) *tailcfg.DERPRegion {
	t.Helper()
	d := derpserver.New(key.NewNode(), logger.Discard)
	t.Cleanup(func() { _ = d.Close() })
	srv := httptest.NewUnstartedServer(derpserver.Handler(d))
	srv.Config.ErrorLog = logger.StdLogger(logger.Discard)
	srv.Config.TLSNextProto = map[string]func(*http.Server, *tls.Conn, http.Handler){}
	srv.StartTLS()
	t.Cleanup(srv.Close)

	udp, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = udp.Close() })
	go func() {
		buf := make([]byte, 65536)
		for {
			n, addr, err := udp.ReadFromUDPAddrPort(buf)
			if err != nil {
				return
			}
			if tx, err := stun.ParseBindingRequest(buf[:n]); err == nil {
				_, _ = udp.WriteToUDPAddrPort(stun.Response(tx, addr), addr)
			}
		}
	}()

	derpPort := srv.Listener.Addr().(*net.TCPAddr).Port
	return &tailcfg.DERPRegion{RegionID: 900, RegionCode: "test", RegionName: "Test relay", Nodes: []*tailcfg.DERPNode{{
		Name: "900a", RegionID: 900, HostName: "127.0.0.1", IPv4: "127.0.0.1", IPv6: "none",
		DERPPort: derpPort, STUNPort: udp.LocalAddr().(*net.UDPAddr).Port, InsecureForTests: true,
	}}}
}

func TestRelayRegion(t *testing.T) {
	if got := RelayRegion(config.Relay{}); got != nil {
		t.Fatal("unset relay should select the public region")
	}
	for _, tc := range []struct {
		host, v4, v6 string
	}{
		{host: "derp.example"},
		{host: "192.0.2.1", v4: "192.0.2.1", v6: "none"},
		{host: "2001:db8::1", v4: "none", v6: "2001:db8::1"},
	} {
		t.Run(tc.host, func(t *testing.T) {
			region := RelayRegion(config.Relay{Host: tc.host, DERPPort: 8443, STUNPort: 3479})
			if region.RegionID == 0 || len(region.Nodes) != 1 {
				t.Fatal("expected a single custom relay node")
			}
			node := region.Nodes[0]
			if node.RegionID != region.RegionID || node.HostName != tc.host ||
				node.IPv4 != tc.v4 || node.IPv6 != tc.v6 ||
				node.DERPPort != 8443 || node.STUNPort != 3479 ||
				node.InsecureForTests || node.CertName != "" || node.STUNOnly {
				t.Fatalf("wrong relay node: %+v", node)
			}
		})
	}
}

func TestCustomRelayOverridesSavedPublicRegion(t *testing.T) {
	database, profiles := openDB(t)
	ctx := t.Context()
	svc := startService(t, database, profiles, Options{
		Enabled: true,
		Region:  RelayRegion(config.Relay{Host: "derp.example", DERPPort: 443, STUNPort: 3478}),
	})
	id, err := svc.store.identity(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if got, err := svc.region(ctx, id); err != nil || got != svc.opts.Region {
		t.Fatalf("configured relay on first start = %v, %v", got, err)
	}
	if id, err := svc.store.identity(ctx); err != nil || id.region != nil {
		t.Fatal("custom relay was saved as the public choice")
	}

	public := &tailcfg.DERPRegion{RegionID: 7, RegionCode: "saved-public"}
	if err := svc.store.saveRegion(ctx, public); err != nil {
		t.Fatal(err)
	}
	saved, err := svc.store.identity(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if got, err := svc.region(ctx, saved); err != nil || got != svc.opts.Region {
		t.Fatalf("configured relay with a saved public region = %v, %v", got, err)
	}
	defaultSvc := startService(t, database, profiles, Options{Enabled: true})
	if got, err := defaultSvc.region(ctx, saved); err != nil || got == nil || got.RegionCode != public.RegionCode {
		t.Fatalf("public relay after removing the override = %v, %v", got, err)
	}
}
