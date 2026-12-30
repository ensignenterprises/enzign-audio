package homeaddr

import (
	"net/netip"
	"testing"
)

func TestChoose(t *testing.T) {
	at := netip.MustParseAddr
	home, virtual := card{true, []netip.Addr{at("fe80::1"), at("192.168.1.20")}}, card{true, []netip.Addr{at("172.20.0.1")}}
	vpn, unplugged := card{false, []netip.Addr{at("10.8.0.2")}}, card{true, []netip.Addr{at("169.254.3.4")}}
	for _, tc := range []struct {
		name, route, want string
		cards             []card
	}{
		{"the way out", "192.168.1.20", "192.168.1.20", []card{virtual, home}},
		{"behind a VPN", "10.8.0.2", "192.168.1.20", []card{vpn, home}},
		{"a public address on the way out", "203.0.113.5", "203.0.113.5", []card{home, {true, []netip.Addr{at("203.0.113.5")}}}},
		{"no internet, only a home network", "", "192.168.1.20", []card{unplugged, home}},
		{"no network", "", "", []card{unplugged}},
		{"only a VPN", "10.8.0.2", "", []card{vpn}},
	} {
		var route netip.Addr
		if tc.route != "" {
			route = at(tc.route)
		}
		got, ok := choose(route, tc.cards)
		if ok != (tc.want != "") || ok && got != at(tc.want) {
			t.Errorf("%s: %v, %v", tc.name, got, ok)
		}
	}
}

func TestFindMatchesAnInterface(t *testing.T) {
	if found, ok := Find(); ok && (!found.Is4() || found.IsLoopback()) {
		t.Fatalf("found %v", found)
	}
}
