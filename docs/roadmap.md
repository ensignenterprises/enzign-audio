# Roadmap

The single plan for Enzign Archive. Tick items when they merge, and edit this
file in the PR that changes the plan. Each milestone should leave something
usable.

## M0: Foundation
- [x] Repo layout, AGENTS.md, ADRs 0001–0010, CI gate
- [x] Server skeleton with contract-generated health and info endpoints
- [x] Branch protection requiring `gate`; private vulnerability reporting on

## M1: Server core: library and streaming
- [x] Platform: SQLite (modernc, WAL), Goose migrations, snapshot before migrate
- [x] Platform: RFC 9457 problem responses, request logging without library data
- [x] Windows: only the signed-in person, administrators and the system can open the data directory, database and snapshots
- [x] Windows: probe from an open file handle so a junction swap cannot redirect FFprobe
- [x] Server tests on Windows in CI, outside the required gate
- [ ] Libraries inside a OneDrive folder: files that are only online, tried on a real PC
- [x] Library: scan folders, probe with FFprobe, store normalized and raw tags, browse and search
- [x] Library folders chosen from the apps: owner-only folder browser, app-added roots alongside start-up roots
- [x] Media: Range/ETag streaming endpoint; transcode only when needed
- [x] Bounded server AAC cache and Android next-track preparation for ALAC and WMA
- [x] iOS next-track preparation where a codec needs conversion
- [x] Desktop next-track preparation
- [ ] Desktop codec fallback when its bundled decoder needs conversion
- [x] Synthetic media fixtures generator in `tests/fixtures`
- [x] Privacy test: library operations make no outbound connections

## M2: Households and pairing
- [x] Profiles and roles; first admin created locally
- [x] tailcat connectivity package: pairing listener, QR, AllowClient, revoke
- [x] Home-network mode: HTTPS with pinned identity, per-device credentials
- [x] Relay configuration (public relays for setup, self-hosted relay option)
- [x] Cross-component tests: local relay, simulated NATs (port the spike's netlab)
- [x] Member profiles: profile API and admin commands; members pair without admin powers; apps show their profile
- [x] Favorites per profile on the server (tracks, albums, books); Android moves device-only favorites up once
- [x] Playlists per profile: create, rename, delete, add, remove, reorder; Android plays and shuffles them
- [x] Progress and recents per profile on the server; Android continue listening and one-time move of device-only positions
- [x] Spoken bookmarks per profile with part, offset, label and note on Android and the server
- [x] Spoken bookmarks on iOS
- [x] Spoken bookmarks on desktop
- [x] Profile picker: several saved pairings per device, switching from More on Android, iOS and desktop, with screen lock for mobile admin profiles ([ADR 0019](decisions/0019-profiles-on-one-device.md))
- [x] Household in the apps for admins: create, rename and delete profiles, invite by QR or shared link, approve, dismiss and revoke devices
- [x] Android and desktop: load missing parts when jumping to a bookmark from a partial queue

## M3: First apps

Development works from Linux or
Windows, and macOS runs only in CI ([ADR 0011](decisions/0011-ios-builds-without-a-mac.md)).

Shared, on Linux:
- [x] Kotlin contract client generation and drift checks on Linux
- [x] Swift contract client generation and drift checks on Linux
- [ ] Shared app fixtures in `tests/fixtures` (queue, progress and sync cases) for both platforms
- [x] `transport/`: Go tailcat loopback bridge; Android build on Linux with gomobile ([ADR 0015](decisions/0015-away-from-home-access.md))
- [x] `transport/`: iOS xcframework
- [ ] `transport/`: desktop build (C ABI)

Android (Linux runners only):
- [x] Project skeleton with ktlint, detekt and unit tests in CI
- [x] Signed release bundle (`.aab`) workflow with the upload key in the `android-beta` environment
- [x] Home Wi-Fi QR pairing and reconnection, album and track browsing, play, pause and seek with Media3
- [x] Background playback and Android media controls, including on the lock screen
- [x] Debug-signed APK task and automated pairing and playback tests with synthetic fixtures
- [x] Native library shelves, album carousel, artists, search, local favorites and recents
- [x] Audiobook queues, chapter seeks, speed controls and device-local resume
- [x] Local TXT, EPUB and PDF bookshelf, animated preview, chapter reader and saved positions
- [x] First-run library folder setup and Library folders settings for admins
- [x] First-run welcome page: connect, read books on the phone, install link
- [ ] Connection status screen like iOS More › Connection: route in use, last failure per route
- [ ] Samsung proof on home Wi-Fi: QR pairing, browsing, play and seek, lock screen, relaunch and battery
- [ ] Emulator tests in CI on Linux

iOS (macOS only where unavoidable):
- [x] Swift core package (API client, queue, progress) with no Apple UI or media imports; tests on Linux
- [x] XcodeGen app; standard hosted macOS job builds for devices and runs iPhone simulator tests, path-filtered
- [ ] SwiftLint and swift-format; iPad simulator tests and UI tests
- [x] `transport/` iOS xcframework built on the macOS job
- [x] Signing with an App Store Connect API key in the protected `ios-beta` environment; cloud-managed certificates, no `.p12` or profiles stored ([ADR 0018](decisions/0018-ios-beta-releases.md))
- [x] `ios-release` TestFlight upload from a manual run on `main` or a `v*` tag
- [x] First TestFlight build installed on the owner's iPhone as an internal tester
- [ ] TestFlight build installed on the owner's iPad
- [x] Pair, browse, play, background playback, lock screen (AVFoundation); universal iPhone and iPad layout
- [x] First-run library folder setup and Library folders settings for admins
- [x] Away-from-home tailcat pairing, favorites, playlists, recents, continue listening and the local reader, as on Android
- [ ] Optional: Xcode Cloud as a second builder within the included hours, if its first-time setup works without a Mac

Desktop:
- [x] Windows and Linux home pairing, album and audiobook browsing, libmpv queue and seeking
- [x] Shared Compose welcome, library navigation, artists, search, favorites, playlists, recents, continue listening and admin folder setup
- [x] Local TXT, EPUB and PDF bookshelf with file import, chapter navigation, saved positions and typography settings
- [x] Linux MPRIS, Windows media keys, unsigned AppImage and MSI CI artifacts
- [x] Include LGPL notices, source archives, patches and build scripts with each desktop package
- [ ] Prioritize Windows SMTC for media controls that coexist with other players
- [x] Accept ADR 0016: keep the SHA-256-pinned prebuilt libmpv builds with their sources in each package
- [ ] Verify audio, media keys, keyring recovery and MSI upgrades on physical devices
- [x] Public Windows and Linux downloads from GitHub releases, with signed checksums
- [ ] Microsoft Store listing, which signs the Windows app for free (owner's decision, 2026-12-29: no paid signing while the app is free)
- [ ] Desktop remote pairing and automatic home/tunnel routing
- [ ] macOS desktop build

Then:
- [x] Android remote pairing over tailcat: pasted or scanned invite, owner approval, home first with automatic tunnel fallback
- [x] Save data away from home: prepared AAC copies of lossless songs on Android and iOS, with a switch for the original ([ADR 0026](decisions/0026-smaller-copies-away-from-home.md))
- [ ] Android phone proof away from home: playback on carrier data, locked screen, battery
- [ ] Lossless playback on carrier data, on either phone
- [x] Open-source licence notices in the apps (tailcat, Tailscale, WireGuard-Go, gomobile and the library engine's Go modules)
- [x] iPhone proof through TestFlight: locked-screen playback, playback on carrier data away from home, battery

## M4: Updates and releases
- [x] Signed multi-arch server images with SBOM and provenance; beta and stable channels
- [x] Install guide, and commands to back up and restore a server
- [x] Apps say when the server or the app is too old for the other
- [ ] Signed server binaries without Docker
- [x] Setup page in the server: name, folders, first phone, people, settings and backup ([ADR 0030](decisions/0030-windows-server-and-setup-page.md))
- [x] Windows server: installer, tray icon, start at sign-in and its own FFmpeg, tried in CI but not published
- [ ] Windows server: safe updates with their switch on the setup page, a try on a real PC, then a public download (ADR 0030 lists the rest)
- [ ] The setup page for NAS installs, which needs its own way to prove who opens it
- [x] Updater helper for Docker Compose installs, with snapshot and automatic rollback ([ADR 0027](decisions/0027-updater-for-docker-installs.md))
- [x] In-app Update: the server from every app, and the Android app through Google Play; iOS opens TestFlight
- [ ] Desktop app updates, which need signed feeds (see store pipelines below)
- [ ] First update from the app on a real NAS, and Google Play's in-app update on a real phone
- [ ] Store pipelines: App Store submission from the TestFlight pipeline, Play internal, beta and production tracks, desktop feeds
- [ ] Store listings: privacy labels and Data safety forms matching ADR 0009 (the `store-screenshots` workflow takes the screenshots; drafts of the text and Play artwork are in `apps/android/store/` and `apps/ios/store/`)

## M5: Port Local Audio features
Reach parity with Local Audio, then move the owner's household over. The
feature parity table, cuts, data mapping and PR order are in
[ADR 0013](decisions/0013-migrate-from-local-audio.md).

Before the switch:
- [x] Member profiles: API, admin commands and pairing per person
- [x] Favorites, playlists, progress and recents stored per profile on the server
- [x] Android Stories groups books by author, narrator and series in numeric order
- [x] Browse these spoken groups on iOS
- [x] Browse these spoken groups on desktop
- [x] Show story folders like albums, with ordered stories, individual listening positions and continuous playback on Android, desktop and iOS
- [x] Search the tracks or parts in album, artist and story details on Android, desktop and iOS
- [x] Open album, artist, story and author details from Now Playing on Android, desktop and iOS
- [x] Add the song being played to a playlist from Now Playing on Android, desktop and iOS
- [x] Browse, play and shuffle music and story folders on Android, desktop and iOS
- [x] Android player: repeat, music queue editing, sleep timer and explicit queue handoff between devices
- [x] Sort dated story titles and filenames chronologically on the shelf and in playback
- [x] Songs tab, library shuffle and Shuffle this artist from the player and artist page on all apps
- [x] Display measured audio levels in the expanded music player on Android, desktop and iOS
- [x] Seek on a wave of the whole song in the expanded music player on Android, desktop and iOS
- [x] iOS: repeat, queue editing, sleep timer and saved queue handoff
- [x] Desktop: repeat, queue editing, sleep timer and saved queue handoff
- [x] Road-trip playback on all apps: buffer ahead, recover after short interruptions, resume music and spoken queues separately, keep shuffle order and rewind after long spoken breaks
- [x] Driving controls, remaining queue time, one-tap spoken bookmarks and continuous series playback
- [x] Continue listening from the bookshelf, switch between reading and music, and keep the iPhone tab bar accessible during narration
- [ ] In-car device proof: locked narration, word highlighting, calls, navigation instructions, short signal loss and reconnecting after a stop
- [ ] Save queues longer than 500 items for server handoff
- [x] Embedded and sidecar cover art on the server and Android
- [x] Display local cover art on iOS
- [x] Display local cover art on desktop
- [x] Server music loudness analysis and Android attenuation
- [ ] Album gain and sample-accurate changes for gapless Android playback
- [x] Track loudness levelling on iOS
- [x] Track loudness levelling on desktop
- [x] Android music browser: track list, filters, sorting, folder navigation and shuffle by library, album, playlist or folder
- [x] Android system theme and optional warm palette
- [x] iOS: music track and folder browser with search and shuffle
- [ ] iOS: track browser sort options and theme choice
- [x] Desktop: track and folder browser, filters, sorting, shuffle controls and theme choice
- [x] Automatic incremental scans with a configurable server interval
- [x] Server admin duplicate candidate report by byte size and duration
- [ ] Android, iOS and desktop duplicate review and byte-for-byte verification
- [ ] Library admin: metadata and cover overrides
- [x] Local Audio importer: track matching, unmatched report, dry run, one-transaction write with refusal to rerun
- [x] Local Audio export archive for ebooks, narrations, custom voices and learn history
- [ ] Restore archived voices when the reader and consent flows are available
- [x] Docker on the NAS (port 4533), and a runbook
- [ ] Switch the household over. Local Audio is stopped, not deleted; the owner retires it by hand.

After the switch:
- [ ] Rename-stable track identity (content hashing in a worker), carrying progress, playlists and favorites across moves
- [ ] Lyrics and karaoke (worker protocol + first GPU worker)
- [x] Shared server folder for TXT, EPUB and PDF files with paged listing and downloads
- [x] Native Android and iOS readers for shared files, with per-profile progress, highlights and notes
- [x] Desktop reader for shared TXT, EPUB and PDF files, with per-profile progress, highlights and notes
- [x] Reader bookmarks synced per profile, a way back after looking around, page and time left, a book slider and a line guide on Android, iOS and desktop
- [x] Search inside a book for words and phrases on Android, iOS and desktop, with the closest passages for a phrase remembered a little wrong
- [x] Search all books on the device and the shared shelf at once, by title and text, on Android, iOS and desktop
- [x] Reader brightness on Android, iOS and desktop, given back to the device when the book closes
- [x] Reader layouts on Android, iOS and desktop: standard, buttons on the right, on the left or at the bottom, where the last three also turn pages by tapping the sides
- [x] A realistic bookcase on Android, iOS and desktop: books slide out, turn and open, and a tap beside the book puts it back
- [ ] Ask the libraries that scanned the two original covers about reuse, or replace the pictures, before the next store release
- [ ] Judge the new reader on a real iPhone: page turns, line guide, bookmarks, search in one and in all books, brightness and layouts
- [x] Ebook uploads and import from the Local Audio archive
- [x] Resumable music and audiobook uploads on Android and desktop
- [x] Music and audiobook upload screen on iOS
- [x] On-device library on Android, iOS and desktop: add, play and delete music and audiobooks without a server ([ADR 0020](decisions/0020-one-engine-and-shared-apps.md))
- [x] Add whole folders on Android, iOS and desktop, skip songs the library has, go on with interrupted imports, and take files from a computer over a cable on iOS
- [ ] On-device library proof on a physical iPhone, Android phone and Windows PC: import speed, a large folder, files from a computer, background playback, returning after a suspension, app update and storage use
- [x] Offline downloads on Android, iOS and desktop: keep a server's albums, stories and playlists on the device, with sync on reconnecting ([ADR 0025](decisions/0025-offline-downloads.md))
- [ ] Offline downloads that go on in the background with nothing playing
- [ ] Copy the on-device library to a server when one is added later
- [x] Device and shared bookshelves with volume grouping, covers, previews and Continue reading
- [x] Whole-book import up to 8 MiB of readable text from a 32 MiB source
- [x] Word-level narration, cross-device resume for shared books, speed controls and sleep timers
- [x] Background narration and sentence skip through phone and desktop media controls
- [x] Clean up voice: less noise, crackle and tape warble in old story recordings, on Android, iOS and desktop ([ADR 0022](decisions/0022-voice-cleanup.md))
- [x] Clean up voice cuts into words less and leaves pauses quieter, after a first listen to family recordings ([ADR 0023](decisions/0023-gentler-voice-cleanup.md))
- [x] Move songs and albums to Stories, and stories to Music, on Android, iOS and desktop
- [ ] Judge the gentler voice cleanup by ear on family recordings, and measure it on the NAS
- [x] Fall back to the downloaded original on Android and iOS when a cleaned story cannot stream. Let listeners switch cleanup off while offline.
- [ ] Add the same automatic fallback to desktop playback
- [ ] Sync the voice cleanup choice between a profile's devices
- [x] Bundled offline Kokoro narration and word timing on arm64 and x86-64 Android, iOS and desktop ([ADR 0021](decisions/0021-on-device-ebook-narration.md))
- [x] Narration without halts inside sentences, whole paragraphs from printed lines, and everyday pronunciation, on Android, iOS and desktop ([ADR 0028](decisions/0028-natural-pacing-for-narration.md))
- [x] Record or import a custom English voice, preview new text, select it for reading and remove it on the device
- [ ] Verify Voice Memos imports and the 30-second limit on an iPhone after switching to Core Audio's file reader
- [ ] Check custom voice likeness, microphone and interruption handling on physical devices with different speakers. Desktop currently imports WAV only.
- [ ] Judge the new narration by ear on real phones: whether it still sounds robotic, the length of the rests, and headphones connected while it reads
- [ ] Qualify Kokoro on physical phones and Windows/Linux laptops for startup, real-time headroom, locked-screen playback, memory, thermal load, battery and distribution size
- [ ] Stored word timings for generated narration, pronunciation overrides and dialogue voices
- [ ] Voice Lab: own and AI voices generated on phones and PCs, with consent safeguards

## M6: Bridges
- [x] Sign in to Spotify on Android without a server, browse playlists, liked songs and saved albums, and play them through the Spotify app (ADR 0017)
- [x] Apple Music on Android, built around the publisher's MusicKit for Android SDK and a developer token signed in CI (ADR 0017)
- [x] Spotify App Remote playback and Apple Music playback without a server on iOS (ADR 0017)
- [ ] Public releases include Apple Music (owner's decision, 2026-12-26) and leave out Spotify until it allows more than its tester list. Publisher keys for test builds, then a real sign-in and playback check on each platform: the Spotify developer app, its client ID and testers. The MusicKit App Service, key and Android SDK are set up. Apple Music plays on the owner's iPhone (build 17); Android is still to be checked on a phone
- [x] Pick a song or an artist inside an Apple Music playlist or album, on Android and iOS
- [x] Shuffle an Apple Music playlist from its songs page on iOS and Android
- [ ] Verify Apple Music catalog search from an empty library, subscription loss, disconnect and reconnect on both stores’ signed builds. Check the Android developer-token update reminder.
- [ ] Playlist import from Spotify and Apple Music, matched to owned files
- [x] Apple Music playback on iOS (MusicKit)
- [ ] Send-to-Kindle; Project Gutenberg, LibriVox and podcasts
