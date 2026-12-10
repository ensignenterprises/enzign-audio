# 0006. Pair and connect over tailcat

Status: Accepted
Date: 2026-12-10

## Context
Users should pair a phone by scanning a QR code and have it work at home and
away, with no cloud account and no port forwarding. A spike
(github.com/Rainbowcastle25/openmusic-tailcat-spike) showed tailcat (by
Tailscale, BSD-3) streams and seeks well. It goes direct through ordinary
home NATs and falls back to an encrypted relay (DERP) on strict carrier NATs
and UDP-blocking networks. tailcat is young and gives no stability
guarantees. It needs internet access to set up a connection.

## Decision
- **Remote access is on by default**, as an "explained at setup, with an off
  switch" feature under ADR 0009. Setup tells the user in one sentence that
  away-from-home traffic may pass through an encrypted relay whose operator
  can see that two devices connect and how much data flows, but not what.
  The same screen offers home-only mode and using their own relay.
- **Pairing:** an admin creates a single-use QR code valid for five minutes.
  It holds a pairing-only tailcat address and a random 128-bit code, and the
  user chooses which profile it's for. The app redeems the code over that
  tunnel; the server binds the app's tailcat key to the profile and returns
  the main address. The main listener admits only bound keys (AllowClient).
- **Revocation** removes the key, closes its streams and disconnects it.
- **Home-network mode** (needed for offline homes): HTTPS on the LAN with a
  server identity pinned by the QR code and a per-device credential. The
  same profiles and revocation apply.
- **In the apps,** a small Go library in `transport/` wraps tailcat and
  exposes a loopback HTTP endpoint with an unguessable path prefix through a
  C ABI. The platform players (AVPlayer, Media3, libmpv) use ordinary HTTP
  against it. Keys live in platform secure storage, excluded from backups.
- tailcat is pinned to an exact version and used only inside `transport/`
  and the server's connectivity package, so it can be replaced.
- Tests use a local relay, never Tailscale's shared relays. Shipping relies
  on the public relays only for setup; we document running a relay.

## Consequences
Zero-config remote access without a cloud account. Away-from-home streaming
on strict NATs depends on relay capacity, so a self-hostable relay option is
a release requirement. Before stable, prove on physical devices: iOS
lock-screen playback, Android background playback and battery drain.
