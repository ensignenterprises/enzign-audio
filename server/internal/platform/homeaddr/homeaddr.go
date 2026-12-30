// Package homeaddr finds the address that phones on the home network can
// reach this computer at.
package homeaddr

import (
	"net"
	"net/netip"
)

// Find returns this computer's IPv4 address on its network, or false while it
// has none. It asks the system which address leads out, which sends nothing.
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
	interfaces, err := net.Interfaces()
	if err != nil {
		return netip.Addr{}, false
	}
	var cards []card
	for _, i := range interfaces {
		c := card{physical: i.Flags&net.FlagUp != 0 && i.Flags&(net.FlagLoopback|net.FlagPointToPoint) == 0 && len(i.HardwareAddr) == 6}
		addrs, err := i.Addrs()
		if err != nil {
			continue
		}
		for _, a := range addrs {
			if prefix, err := netip.ParsePrefix(a.String()); err == nil {
				c.addrs = append(c.addrs, prefix.Addr().Unmap())
			}
		}
		cards = append(cards, c)
	}
	return choose(route, cards)
}

// card is a network interface. A VPN's has no hardware address, and phones at
// home can't reach the PC through it.
type card struct {
	physical bool
	addrs    []netip.Addr
}

// choose takes the address that leads out. If that is a VPN's, it takes the
// first home address of a real network card instead.
func choose(route netip.Addr, cards []card) (netip.Addr, bool) {
	var first netip.Addr
	for _, c := range cards {
		if !c.physical {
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
	return first, first.IsValid()
}
