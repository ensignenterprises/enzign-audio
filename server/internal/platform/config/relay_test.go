package config

import (
	"strings"
	"testing"
)

func TestRelayConfig(t *testing.T) {
	for _, tc := range []struct {
		name string
		vars map[string]string
		args []string
		want Relay
	}{
		{name: "public default"},
		{name: "host defaults", args: []string{"-derp-host", "Derp.Example."}, want: Relay{
			Host: "derp.example", DERPPort: 443, STUNPort: 3478,
		}},
		{name: "environment", vars: map[string]string{
			"ENZIGN_AUDIO_DERP_HOST": "relay.example.net",
			"ENZIGN_AUDIO_DERP_PORT": "8443",
			"ENZIGN_AUDIO_STUN_PORT": "3479",
		}, want: Relay{Host: "relay.example.net", DERPPort: 8443, STUNPort: 3479}},
		{name: "flags override environment", vars: map[string]string{
			"ENZIGN_AUDIO_DERP_HOST": "https://invalid.example",
			"ENZIGN_AUDIO_DERP_PORT": "invalid",
			"ENZIGN_AUDIO_STUN_PORT": "invalid",
		}, args: []string{"-derp-host=ALT.Example.", "-derp-port=65535", "-stun-port=1"}, want: Relay{
			Host: "alt.example", DERPPort: 65535, STUNPort: 1,
		}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg, err := Load(tc.args, env(tc.vars))
			if err != nil || cfg.Relay != tc.want {
				t.Fatalf("relay = %+v, %v, want %+v", cfg.Relay, err, tc.want)
			}
		})
	}
}

func TestInvalidRelayConfig(t *testing.T) {
	for _, host := range []string{
		"", " derp.example", "derp.example:443", "https://derp.example", "user@derp.example",
		"derp.example/derp", "derp.example?x=1", "derp..example", "-relay.example",
		strings.Repeat("a", 64) + ".example", "a_b.example", "singlelabel", "999.0.0.1",
		"192.0.2.1", "2001:db8::1", "::", "0.0.0.0", "::ffff:0.0.0.0", "255.255.255.255", "ff02::1", "fe80::1%eth0", "::ffff:192.0.2.1%eth0", "[2001:db8::1]",
	} {
		if _, err := Load([]string{"-derp-host", host}, env(nil)); err == nil {
			t.Errorf("invalid host %q was accepted", host)
		}
	}
	for _, flag := range []string{"-derp-port", "-stun-port"} {
		if _, err := Load([]string{flag, "443"}, env(nil)); err == nil {
			t.Errorf("%s was accepted without -derp-host", flag)
		}
		for _, port := range []string{"", "0", "-1", "65536", "https", " 443", "0x443"} {
			if _, err := Load([]string{"-derp-host", "derp.example", flag, port}, env(nil)); err == nil {
				t.Errorf("invalid %s value %q was accepted", flag, port)
			}
		}
	}
}
