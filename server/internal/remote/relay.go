package remote

import (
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
	return &tailcfg.DERPRegion{
		RegionID:   id,
		RegionCode: "custom",
		RegionName: "Custom relay",
		Nodes:      []*tailcfg.DERPNode{node},
	}
}
