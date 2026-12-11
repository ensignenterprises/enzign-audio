package config

import (
	"errors"
	"flag"
	"fmt"
	"net/netip"
	"strconv"
	"strings"
)

// Relay describes one host serving both DERP over TLS and STUN over UDP.
type Relay struct {
	Host     string
	DERPPort uint16
	STUNPort uint16
}

func relayFlag(fs *flag.FlagSet, dest *string, name, usage string) {
	fs.Func(name, usage, func(value string) error {
		if value == "" {
			return errors.New("must not be empty")
		}
		*dest = value
		return nil
	})
}

func parseRelay(host, derpPort, stunPort string) (Relay, error) {
	if host == "" {
		if derpPort != "" || stunPort != "" {
			return Relay{}, errors.New("config: derp-port and stun-port require derp-host")
		}
		return Relay{}, nil
	}

	if ip, err := netip.ParseAddr(host); err == nil {
		unmapped := ip.Unmap()
		if ip.Zone() != "" || (!unmapped.IsGlobalUnicast() && !unmapped.IsLoopback()) {
			return Relay{}, errors.New("config: derp-host must be an unscoped unicast address")
		}
		host = unmapped.String()
	} else {
		host = strings.ToLower(strings.TrimSuffix(host, "."))
		if !isRelayDNSName(host) {
			return Relay{}, errors.New("config: derp-host must be a DNS name or an IP address")
		}
	}

	derp, err := parseRelayPort("derp-port", derpPort, 443)
	if err != nil {
		return Relay{}, err
	}
	stun, err := parseRelayPort("stun-port", stunPort, 3478)
	if err != nil {
		return Relay{}, err
	}
	return Relay{Host: host, DERPPort: derp, STUNPort: stun}, nil
}

func isRelayDNSName(host string) bool {
	if len(host) > 253 || !strings.Contains(host, ".") {
		return false
	}
	for label := range strings.SplitSeq(host, ".") {
		if len(label) == 0 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for _, r := range label {
			if (r < 'a' || r > 'z') && (r < '0' || r > '9') && r != '-' {
				return false
			}
		}
	}
	// An all-numeric final label can make a malformed IP look like DNS.
	last := host[strings.LastIndexByte(host, '.')+1:]
	return strings.ContainsAny(last, "abcdefghijklmnopqrstuvwxyz")
}

func parseRelayPort(name, value string, fallback uint16) (uint16, error) {
	if value == "" {
		return fallback, nil
	}
	port, err := strconv.ParseUint(value, 10, 16)
	if err != nil || port == 0 {
		return 0, fmt.Errorf("config: %s must be an integer from 1 to 65535", name)
	}
	return uint16(port), nil
}
