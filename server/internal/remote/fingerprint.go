package remote

import (
	"crypto/sha256"
	"encoding/base32"

	"tailscale.com/types/key"
)

// Fingerprint returns a 16-character code (80 bits) derived from a device's
// tailcat key, grouped as XXXX-XXXX-XXXX-XXXX. The app shows the value the
// server returned at redemption, so an admin can match a pending device to
// the phone in front of them. It is empty for the zero key.
func Fingerprint(k key.NodePublic) string {
	if k.IsZero() {
		return ""
	}
	sum := sha256.Sum256(k.AppendTo([]byte("enzign-audio device fingerprint v1\x00")))
	code := base32.StdEncoding.EncodeToString(sum[:10])
	return code[0:4] + "-" + code[4:8] + "-" + code[8:12] + "-" + code[12:16]
}
