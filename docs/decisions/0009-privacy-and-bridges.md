# 0009. Privacy promise and service bridges

Status: Accepted
Date: 2026-12-10

## Context
The product's promise is that your library stays yours. Users also want one
place for music, books and stories they get from other services.

## Decision
**The promise:** library data never leaves the user's server and devices,
except through features listed here that the user turned on. We collect no
telemetry or analytics.

Features allowed to send data off the user's devices, all opt-in or disclosed at setup:

| Feature | What leaves | Default |
| --- | --- | --- |
| Remote access (ADR 0006) | Encrypted traffic via a relay; the relay sees metadata only | On, disclosed at setup |
| Update checks (ADR 0007) | Release metadata requests to GitHub/GHCR | On, can be turned off |
| Service bridges (below) | What that service's API needs | Off until connected |

**Bridges** use official APIs and SDKs only. No DRM circumvention, no
scraping behind logins, no downloading protected media.

- Spotify, Apple Music: import playlists and match them to owned files.
  Playback through the official SDK where allowed (MusicKit on iOS first).
- Kindle: send-to-Kindle, and importing DRM-free books the user owns.
- Open sources (Project Gutenberg, LibriVox, podcasts): full support.

Adding a row to this table needs a new ADR.

## Consequences
Every outbound network call in the server must belong to a listed feature;
tests assert that library operations make no outbound connections.
