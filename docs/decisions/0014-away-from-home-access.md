# 0014. Away-from-home access: embedded tailcat, home first, owner approval

Status: Proposed
Date: 2026-12-12

## Context
The Android app works only on the server's home network. The owner wants
friends and family to use it from anywhere once it is on Play internal
testing. Most testers are not technical. ADR 0006 chose tailcat and the
server already pairs over it, but no app could use it yet.

The owner already runs a Tailscale tailnet. A subnet router (`home-gateway`)
exposes Traefik and Pi-hole to invited tailnet members, with split DNS for
the home domain. Devices that are only shared with someone cannot use subnet
routes or split DNS. The owner's GameLink app reaches game servers through
tailcat too: secret invites, per-device keys, a host who approves each key,
and revocation.

Options compared for a tester on Android:

| Option | Tester steps | Exposure | Cost | Fit |
| --- | --- | --- | --- | --- |
| Invite testers into the tailnet, grant `tag:enzign` | Install Tailscale, sign in, accept invite, keep the VPN on | Tailnet members only | Free plan caps users; more need a paid plan | Uses the existing tailnet, but Android allows one VPN at a time |
| Share the server node with each tester | Install Tailscale, create an account, accept share, keep the VPN on | Only the shared node | Free | Shared devices can't use the existing subnet routes or split DNS, so the server must be its own node |
| Tailscale Funnel | None | The API and pairing on the public internet | Free, bandwidth-limited | Needs a policy change (`funnel` node attribute); every scanner on the internet can reach the server |
| Router port forward or a cloud relay of our own | None | Public port, or a server we must run | Domain, VPS or both | Router and DNS changes; contrary to ADR 0006 |
| **tailcat inside the app (chosen)** | Scan or paste one invite, then wait for approval | Only keys the owner approved; no public listener | Free; public DERP relays, or the owner's own | No tailnet, account or VPN; works next to any VPN |

## Decision
- **The app embeds tailcat.** `transport/` holds a Go module: `bridge`
  serves one server's tailcat address as a loopback HTTP origin, and
  `mobile` exposes it to Android through gomobile (`Transport`, `Bridge`).
  Every request must carry the bridge's random 256-bit path prefix and its
  own `Host`; anything else gets 404 and never reaches the tunnel. Android
  allows cleartext only to `127.0.0.1`. The tunnel is WireGuard to the server
  key named in the address, so the bridge needs no TLS.
  This is the loopback bridge ADR 0006 planned; Android uses gomobile's JNI
  bindings rather than a hand-written C ABI.
- **Home first, then away.** A pairing can hold a pinned home origin
  (ADR 0006's LAN mode) and a tailcat address. Library and media requests
  use one stable origin (`https://paired-server.invalid`) that the app's
  HTTP client rewrites per request. It probes the home server's health with
  a 1.5-second connect timeout and otherwise uses the tunnel. A GET or HEAD
  that fails at home is retried once away. While away it rechecks home at
  most once a minute, and every network change starts again at home. The
  bearer credential goes only to the pinned home server.
- **The owner approves each phone,** following GameLink. Redeeming a
  tailcat code creates a *pending* device. Pending devices get 403
  (`device-pending-approval`) on both transports until an admin runs
  `enzign-audio approve DEVICE-ID`. `enzign-audio devices` lists them with a
  16-character fingerprint of the device key, which the phone also shows.
  `enzign-audio revoke` dismisses a pending device or revokes an approved
  one. Pending devices expire after 24 hours. Home-only codes stay approved
  on redemption, because the person is on the owner's network.
- **Invites can last a day.** Because redemption only queues a request, a
  tailcat code may be valid for 5 to 1440 minutes (`pair -valid 24h`). It
  still works once, and at most three are open at a time. The app can paste
  the link, because a friend can't scan a QR on their own screen.
- **Relays.** Addresses embed their relay. The bridge refuses relay nodes
  that skip TLS verification, as GameLink does. Tests use a loopback relay.

### Compared with GameLink

| | GameLink | Enzign Audio |
| --- | --- | --- |
| Invite | Long-lived secret server address | Single-use code on a pairing-only address; the main address is sent only after redemption |
| Who can queue a request | Anyone who knows the server key (log-parsed refused handshakes) | Only holders of an unused code, with a device name |
| Pending list | 32 per game, 24 h, rate-limited | Bounded by three open codes, 24 h |
| Unapproved device sees | Silence, same as offline | 403 "waiting for approval" |
| Revoke | Restart the game server without the key | Delete the row, cancel requests, close connections |
| Rotation | Replace the per-game key, keep approvals | Not needed: codes are single-use; the main address isn't shared |
| Relay checks | Reject insecure and private relays, pin DNS | Reject insecure relays; no DNS pinning yet |
| Build tags | `build-tags.txt` plus `ts_omit_ssh` | Same |

**What is shared:** the model (secret address, per-device key, explicit
approval, revocation, refusing insecure relays) and the build tags. **What
is not:** code. GameLink is GPL-3.0 and Enzign Audio may not link GPL code
(AGENTS.md non-negotiable 5), and GameLink's invite checks call its Rust
core. Candidates for a later shared, permissively licensed Go module, if the
GameLink authors relicense them: relay-address validation and DNS pinning,
the loopback forwarding loop, and the device-key text format. Each app
would then depend on a tagged release of that module, never a branch.

### Audio, battery and size
- An in-process test forces the relay path (`TS_DEBUG_ALWAYS_USE_DERP`)
  over a loopback DERP relay and streams a lossless-sized file with seeks.
  It ran at about 52 Mb/s on the development laptop, 5.6 times the bitrate
  of 24-bit/192 kHz stereo. That bounds the bridge and relay software only.
  Real relay throughput depends on Tailscale's public relays (or the
  owner's) and the phone's network, and was **not measured**; the relay
  path is slower than a direct one. No lower-bitrate fallback is built.
- The tunnel lives in the app process, owned by the paired connection.
  During playback Media3's foreground service keeps the process alive and
  holds a Wi-Fi and wake lock (`WAKE_MODE_NETWORK`), so the tunnel stays up
  with the screen off. Behaviour after long Doze periods while paused is
  untested on a phone.
- The bridge adds about 15 MB of native code per ABI (about 5.6 MB
  compressed for arm64). Play delivers one ABI per phone. The bundle carries
  arm64, armv7 and x86_64.

## Consequences
- Testers install only the app. The owner's tailnet, policy, DNS and router
  are unchanged.
- Relay operators (Tailscale by default) see which keys talk and how much,
  not what (ADR 0009's existing disclosure). A self-hosted relay
  (`-derp-host`) removes Tailscale from the path.
- The owner must approve each phone from the server's shell.
- Building the app needs Go and the Android NDK; CI builds the bridge.
- The shipped app now includes BSD-3-Clause code (tailcat, Tailscale,
  WireGuard-Go, gomobile). Its notices must appear in the app's licences
  before a public release.
- A revoked phone's tunnel shows as unreachable rather than 401 once its
  key is dropped; the app keeps its pairing until the user removes it. A
  phone still waiting for approval gives up after the 24-hour window.
- A tailcat client announces itself to the server once, so the bridge
  replaces its client after a failed dial; otherwise phones away from home
  would stay disconnected after every server restart.
