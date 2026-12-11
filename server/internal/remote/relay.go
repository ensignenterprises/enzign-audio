package remote

import (
	"net/netip"

	"tailscale.com/tailcfg"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/config"
)

// RelayRegion converts the validated relay settings into a single embedded
// tailcat region. The host is also the TLS name verified by upstream DERP.
func RelayRegion(relay config.Relay) *tailcfg.DERPRegion {
	if relay.Host == "" {
		return nil
	}
	const id = 900
	node := &tailcfg.DERPNode{
		Name:     "900a",
		RegionID: id,
		HostName: relay.Host,
		DERPPort: int(relay.DERPPort),
		STUNPort: int(relay.STUNPort),
	}
	if ip, err := netip.ParseAddr(relay.Host); err == nil {
		// With a literal, disable the other family and supply the STUN IP
		// explicitly. DNS names resolve on each device instead.
		node.IPv4, node.IPv6 = "none", "none"
		if ip.Is4() {
			node.IPv4 = relay.Host
		} else {
			node.IPv6 = relay.Host
		}
	}
	return &tailcfg.DERPRegion{
		RegionID:   id,
		RegionCode: "custom",
		RegionName: "Custom relay",
		Nodes:      []*tailcfg.DERPNode{node},
	}
}
