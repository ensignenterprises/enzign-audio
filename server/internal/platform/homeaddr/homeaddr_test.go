package homeaddr

import (
	"net/netip"
	"testing"
)

func TestChoose(t *testing.T) {
	with := func(hardware, gateway bool, addrs ...string) card {
		c := card{hardware: hardware, gateway: gateway}
		for _, a := range addrs {
			c.addrs = append(c.addrs, netip.MustParseAddr(a))
		}
		return c
	}
	wifi, wifiOff := with(true, true, "fe80::1", "192.168.1.20"), with(true, false, "169.254.3.4")
	machines, vpn := with(false, false, "192.168.56.1"), with(false, false, "10.8.0.2")
	for _, tc := range []struct {
		name, route, want string
		cards             []card
	}{
		{"the way out", "192.168.1.20", "192.168.1.20", []card{machines, wifi}},
		{"a VPN is the way out", "10.8.0.2", "192.168.1.20", []card{machines, vpn, wifi}},
		{"a VPN with a router", "10.8.0.2", "192.168.1.20", []card{with(false, true, "10.8.0.2"), wifi}},
		{"cable and Wi-Fi", "192.168.1.30", "192.168.1.30", []card{wifi, with(true, true, "192.168.1.30")}},
		{"a public address on the way out", "203.0.113.5", "203.0.113.5", []card{wifi, with(true, true, "203.0.113.5")}},
		{"Hyper-V shares the card", "192.168.1.40", "192.168.1.40", []card{machines, with(false, true, "192.168.1.40")}},
		{"a network without a router", "", "192.168.1.50", []card{machines, with(true, false, "192.168.1.50")}},
		{"Wi-Fi is off", "", "", []card{machines, wifiOff}},
		{"only a VPN", "10.8.0.2", "", []card{vpn}},
		{"nothing", "", "", nil},
	} {
		var route netip.Addr
		if tc.route != "" {
			route = netip.MustParseAddr(tc.route)
		}
		got, ok := choose(route, tc.cards)
		if ok != (tc.want != "") || ok && got != netip.MustParseAddr(tc.want) {
			t.Errorf("%s: %v, %v", tc.name, got, ok)
		}
	}
}

func TestFindOnThisComputer(t *testing.T) {
	found, ok := Find()
	t.Logf("found an address: %v", ok) // a test computer may have no network
	if ok && (!found.Is4() || !found.IsGlobalUnicast()) {
		t.Fatalf("found %v", found)
	}
}
