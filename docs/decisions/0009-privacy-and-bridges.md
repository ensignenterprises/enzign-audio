# 0009. Privacy promise and service bridges

Status: Accepted. Update checks also contact Sigstore since [0027](0027-updater-for-docker-installs.md).
Date: 2026-12-10

## Context
The product's promise is that your library stays yours. Users also want one
place for music, books and stories they get from other services.

## Decision
**The promise:** library data never leaves the user's server and devices,
except through the features listed here. We collect no telemetry or
analytics.

Each listed feature is either **off until the user turns it on**, or **on by
default but explained in plain words at setup, with an off switch** shown
right there. Nothing else may send data off the user's devices.

| Feature | What leaves | Default |
| --- | --- | --- |
| Remote access (ADR 0006) | End-to-end encrypted traffic, sometimes through a relay that sees only that two devices connect and how much data flows | On, explained at setup with an off switch |
| Update checks (ADR 0007) | Release metadata requests to GitHub/GHCR; no library data | On, explained at setup with an off switch |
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
