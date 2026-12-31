//go:build !windows

package homeaddr

import (
	"net"
	"net/netip"
	"slices"
)

// cards knows less than on Windows: a hardware address stands for hardware,
// and only the interface that leads out counts as having a router.
func cards(route netip.Addr) []card {
	interfaces, err := net.Interfaces()
	if err != nil {
		return nil
	}
	var out []card
	for _, i := range interfaces {
		if i.Flags&net.FlagUp == 0 || i.Flags&(net.FlagLoopback|net.FlagPointToPoint) != 0 || len(i.HardwareAddr) != 6 {
			continue
		}
		addrs, err := i.Addrs()
		if err != nil {
			continue
		}
		c := card{hardware: true}
		for _, a := range addrs {
			if prefix, err := netip.ParsePrefix(a.String()); err == nil {
				c.addrs = append(c.addrs, prefix.Addr().Unmap())
			}
		}
		c.gateway = slices.Contains(c.addrs, route)
		out = append(out, c)
	}
	return out
}
