# Roadmap

The single plan for Enzign Audio. Tick items when they merge, and edit this
file in the PR that changes the plan. Each milestone should leave something
usable.

## M0: Foundation
- [x] Repo layout, AGENTS.md, ADRs 0001–0010, CI gate
- [x] Server skeleton with contract-generated health and info endpoints
- [ ] Branch protection requiring `gate`; private vulnerability reporting on

## M1: Server core: library and streaming
- [ ] Platform: SQLite (modernc, WAL), Goose migrations, snapshot before migrate
- [ ] Platform: RFC 9457 problem responses, request logging without library data
- [ ] Library: scan folders, probe with FFprobe, store normalized and raw tags
- [ ] Media: Range/ETag streaming endpoint; transcode only when needed
- [x] Synthetic media fixtures generator in `tests/fixtures`
- [ ] Privacy test: library operations make no outbound connections

## M2: Households and pairing
- [ ] Profiles and roles; first admin created locally
- [ ] tailcat connectivity package: pairing listener, QR, AllowClient, revoke
- [ ] Home-network mode: HTTPS with pinned identity, per-device credentials
- [ ] Relay configuration (public relays for setup, self-hosted relay option)
- [ ] Cross-component tests: local relay, simulated NATs (port the spike's netlab)

## M3: First apps
- [ ] `transport/`: Go tailcat loopback bridge with C ABI and builds for each platform
- [ ] Contract client generation for Swift and Kotlin in CI
- [ ] Android: pair, browse, play, background playback, lock screen
- [ ] iOS: pair, browse, play, background playback, lock screen
- [ ] Desktop: pair, browse, play with libmpv, OS media controls
- [ ] Physical-device proof: locked-screen playback, carrier NAT, battery

## M4: Updates and releases
- [ ] Signed multi-arch images and binaries, SBOM, provenance; beta and stable channels
- [ ] Updater helper for Docker Compose installs, with snapshot and automatic rollback
- [ ] In-app Update: app only, or app and server
- [ ] Store pipelines: TestFlight/App Store, Play tracks, desktop feeds

## M5: Port Local Audio features
- [ ] Playlists, favorites, shuffle by library/album/playlist/folder
- [ ] Spoken media: progress, chapters, bookmarks
- [ ] Ebook reader with narration and pronunciation overrides
- [ ] Lyrics and karaoke (worker protocol + first GPU worker)
- [ ] Import proposals, duplicates, local artwork
- [ ] Migrate the owner's NAS from Local Audio, then retire Local Audio

## M6: Bridges
- [ ] Playlist import from Spotify and Apple Music, matched to owned files
- [ ] Apple Music playback on iOS (MusicKit)
- [ ] Send-to-Kindle; Project Gutenberg, LibriVox and podcasts
