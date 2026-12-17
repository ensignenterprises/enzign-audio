# 0020. One library engine and shared app screens

Status: Accepted
Date: 2026-12-17

## Context

[ADR 0017](0017-streaming-sign-in-in-apps.md) lets people use Spotify and
Apple Music from a phone without pairing a server. They should also be able
to import their own ebooks and audio files, read and play them, and keep
their place without setting up a server. Library rules need to give the same
results across platforms, including when the catalog is on the device.

The existing app, catalog, ebook shelf, favorites, playlists, progress,
modernc SQLite and Goose packages compile for `android/arm64` and
`ios/arm64` with cgo disabled. The iOS check compiles Go packages on Linux.
Xcode linking and device behavior still need verification. On an Android
15 x86-64 emulator, the first build died with a seccomp SIGSYS on the legacy
Linux `lstat` syscall. The spike switches Android to the ncruces SQLite
driver with FTS5, which uses a Go filesystem layer. The NAS server still
uses modernc.

The spike reuses the generated HTTP router. The Go test listed and opened
a synthetic text book, indexed a tagged AAC audiobook with an in-process MP4
reader, served an audio range and recovered a listening position after
reopening SQLite. It verified the loopback TLS pin, rejected missing and
wrong credentials and checked bearer rotation. The existing ebook routes
are read-only. Embedded chapters, cover extraction and native file import
still need implementation for release.

The corrected three-ABI Android AAR is 33.71 MB, up from 19.03 MB for
transport alone. Its compressed arm64 library grew from 5.98 MB to
10.23 MB. Both builds use the transport release flags. The combined build
also selects the server module's newer Tailscale dependency.

On an offline Android 15 x86-64 emulator, a test APK loaded the combined
gomobile library and used the generated Kotlin client to list the synthetic
ebook and audiobook over pinned loopback HTTPS. One run took 169 ms to open
a fresh database and start the engine after JNI was loaded. The first ebook
and audiobook responses arrived after 2.60 s and 2.85 s from that start.
Reopening the existing database and closing the engine took 27 ms. Process
PSS was 30,482 KiB before JNI, 47,367 KiB after JNI, and 78,581 KiB after the
scan and client calls. These readings include the test APK and Kotlin HTTP
client. Repeat on physical devices before setting the app's size and
startup targets.

## Decision

**One Go engine.** The Go code in `server/` owns library grouping, search,
filters, sorting, folder trees, playlists, favorites and progress. The
standalone server and the engine running inside an app use the same SQLite
schema, feature packages and generated API from `api/public/`. App screens
use the generated client for either source. Each local library has its own
database and profile. The native file picker imports files into
app-controlled storage or provides a platform-supported handle. The engine
indexes the files. A server pairing grants access to that server's separate
catalog and profiles. Streaming sign-in and playback stay in the apps under
ADR 0017.

**Embedded boundaries.** Put the gomobile entry point under
`server/embedded` and compose the existing feature packages from
`server/internal/app`. The local listener binds an ephemeral port on
`127.0.0.1`, pins its TLS key, and uses the approved device/profile bearer
model from [ADR 0006](0006-connectivity-tailcat.md). The native startup call
provisions the credential directly and keeps it in memory. The engine
disables network pairing, relay startup and external transcodes. SQLite,
its sidecars and staged migrations use app-private storage. Exclude the
database, imported files and credentials from cloud backups. Native code
starts the engine off the UI thread and owns suspension and shutdown. Local
inputs stay on the device under [ADR 0009](0009-privacy-and-bridges.md).

**One Compose UI for Android and desktop.** Put screens and shared state in
`shared/kotlin`. Keep file pickers, platform playback, secure storage and
OS integrations in each app. The structure batch already owns this move.

**SwiftUI for iOS.** Keep Apple's native UI and media integration as
specified in [ADR 0005](0005-native-clients.md). Port every user-facing
Compose feature to SwiftUI in the same batch so Android, desktop and iOS
stay level. The clients keep their own platform presentation and call the
same Go operations.

## Consequences

- Keep index and grouping rules under test with the same synthetic media
  for local and NAS use. Server and app releases can update their engines
  independently within the existing API compatibility rules.
- Use platform metadata readers behind the existing Go probe boundary for
  duration, tags and art where they cover the supported formats. Verify
  Android chapter support with synthetic container fixtures and use a bounded
  in-process parser for chapter formats the platform cannot expose. Keep
  normalization and grouping in Go. Continue using FFprobe on the server.
- The app's file picker must resolve Android content URIs and iOS
  security-scoped URLs. The SQLite database needs a writable local filesystem
  with locking, WAL and enough room for staged snapshots. Verify migration
  and restore on each supported platform.
- Run the combined bindings on macOS CI and test on physical iOS and Android
  devices. Verify cold and resumed startup, background playback and
  interruption, stale credentials, and cancellation while a file is being
  indexed. Check package size and memory on real hardware before rollout.
  Desktop needs a native binding or supervised local engine process for
  Windows and Linux.
- The read-only ebook shelf can list and serve imported files. Define import
  and write behavior before exposing it in the apps. Any new HTTP operation
  starts in OpenAPI.

## Alternatives

- **Kotlin Multiplatform for library logic on iOS.** Kotlin/Native iOS builds
  still need a Mac, and library rules would have to be moved out of Go or
  maintained in two engines. The existing Go server already implements the
  rules and exposes the contract the apps use.
- **Compose on iOS.** It could share more screens, but the owner chose
  SwiftUI to retain the native iOS feel and platform interactions.
- **App-only library logic.** Each platform would need its own catalog
  behavior or a second shared implementation alongside the server. A change
  to grouping, search or progress would have more paths to keep compatible.
