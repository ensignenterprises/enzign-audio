// Package transport is the gomobile surface of the tailcat bridge. Android
// calls it as com.ensignenterprises.audio.transport.Transport and iOS as the
// Transport framework (TransportStart and friends). It uses only
// strings and errors so the generated bindings stay small and stable.
package transport

import (
	// An app can hold only one Go runtime, so tools/build-transport.sh binds
	// the on-device library engine (ADR 0020) into the same native library.
	_ "github.com/ensignenterprises/enzign-audio/server/embedded"

	"github.com/ensignenterprises/enzign-audio/transport/bridge"
)

// Bridge is a running loopback bridge to one server.
type Bridge struct {
	b *bridge.Bridge
}

// NewDeviceKey returns a new device key. Store it in secure storage; the
// server admits the device by this key after pairing.
func NewDeviceKey() string {
	return bridge.NewKey()
}

// CheckAddress returns an error unless address is a usable tailcat address.
func CheckAddress(address string) error {
	_, err := bridge.ParseAddress(address, bridge.Options{})
	return err
}

// Start opens a bridge to address that authenticates as deviceKey.
func Start(address, deviceKey string) (*Bridge, error) {
	addr, err := bridge.ParseAddress(address, bridge.Options{})
	if err != nil {
		return nil, err
	}
	k, err := bridge.ParseKey(deviceKey)
	if err != nil {
		return nil, err
	}
	b, err := bridge.Start(addr, k, bridge.Options{})
	if err != nil {
		return nil, err
	}
	return &Bridge{b: b}, nil
}

// BaseURL returns the loopback base URL, ending in a slash.
func (b *Bridge) BaseURL() string {
	return b.b.BaseURL()
}

// Close stops the bridge and its tunnel. It is safe to call more than once.
func (b *Bridge) Close() error {
	return b.b.Close()
}
