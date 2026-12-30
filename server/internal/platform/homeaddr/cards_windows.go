package homeaddr

import (
	"errors"
	"net/netip"
	"unsafe"

	"golang.org/x/sys/windows"
)

// hardwareInterface is the first bit of MIB_IF_ROW2's InterfaceAndOperStatusFlags.
const hardwareInterface = 1

func cards(netip.Addr) []card {
	const flags = windows.GAA_FLAG_INCLUDE_GATEWAYS | windows.GAA_FLAG_SKIP_ANYCAST | windows.GAA_FLAG_SKIP_MULTICAST | windows.GAA_FLAG_SKIP_DNS_SERVER
	size := uint32(16 << 10)
	var buffer []byte
	var first *windows.IpAdapterAddresses
	for {
		buffer = make([]byte, size)
		first = (*windows.IpAdapterAddresses)(unsafe.Pointer(&buffer[0])) // #nosec G103 -- Windows fills in this list.
		err := windows.GetAdaptersAddresses(windows.AF_INET, flags, 0, first, &size)
		if err == nil {
			break
		}
		if !errors.Is(err, windows.ERROR_BUFFER_OVERFLOW) || int(size) <= len(buffer) {
			return nil
		}
	}
	var out []card
	for a := first; a != nil; a = a.Next {
		if a.OperStatus != windows.IfOperStatusUp || a.IfType != windows.IF_TYPE_ETHERNET_CSMACD && a.IfType != windows.IF_TYPE_IEEE80211 {
			continue
		}
		row := windows.MibIfRow2{InterfaceIndex: a.IfIndex}
		c := card{gateway: a.FirstGatewayAddress != nil}
		if windows.GetIfEntry2Ex(windows.MibIfEntryNormal, &row) == nil {
			c.hardware = row.InterfaceAndOperStatusFlags&hardwareInterface != 0
		}
		for u := a.FirstUnicastAddress; u != nil; u = u.Next {
			if ip, ok := netip.AddrFromSlice(u.Address.IP()); ok {
				c.addrs = append(c.addrs, ip.Unmap())
			}
		}
		out = append(out, c)
	}
	return out
}
