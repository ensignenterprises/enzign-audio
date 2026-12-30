// Package homeaddr finds the address that phones on the home network can
// reach this computer at.
package homeaddr

import (
	"net"
	"net/netip"
)

// Find returns this computer's IPv4 address on its network, or false while it
// has none. It only asks the system, which sends nothing.
func Find() (netip.Addr, bool) {
	var route netip.Addr
	// Connecting a UDP socket only looks up the route. The address is from a
	// range that is reserved for documentation (RFC 5737).
	if c, err := net.Dial("udp4", "192.0.2.1:9"); err == nil {
		if local, ok := c.LocalAddr().(*net.UDPAddr); ok {
			route = local.AddrPort().Addr().Unmap()
		}
		_ = c.Close()
	}
	return choose(route, cards(route))
}

// card is an active network interface.
type card struct {
	// hardware is false for adapters that a program made, such as a VPN's or
	// a virtual machine's.
	hardware bool
	// gateway says that the interface leads to a router, as a home network
	// does. A network between this computer and its virtual machines doesn't.
	gateway bool
	addrs   []netip.Addr
}

// choose takes an address on a network that phones can be on: best a real
// card with a router, then a virtual one with a router, as Hyper-V makes when
// it shares the real card, then a real card without a router. In each group
// the address that leads out goes first.
func choose(route netip.Addr, cards []card) (netip.Addr, bool) {
	for _, group := range []card{{hardware: true, gateway: true}, {gateway: true}, {hardware: true}} {
		var first netip.Addr
		for _, c := range cards {
			if c.hardware != group.hardware || c.gateway != group.gateway {
				continue
			}
			for _, a := range c.addrs {
				if !a.Is4() || !a.IsGlobalUnicast() {
					continue
				}
				if a == route {
					return a, true
				}
				if !first.IsValid() && a.IsPrivate() {
					first = a
				}
			}
		}
		if first.IsValid() {
			return first, true
		}
	}
	return netip.Addr{}, false
}
