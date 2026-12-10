# 0005. Native apps: SwiftUI, Kotlin/Compose

Status: Accepted
Date: 2026-12-10

## Context
The owner chose fully native apps over wrapping a web UI. Background audio,
lock-screen controls, CarPlay, Android Auto, offline downloads and MusicKit
all work best through the platform's own media stack.

## Decision
- **iPhone/iPad:** Swift + SwiftUI, AVFoundation (AVQueuePlayer, background
  audio, Now Playing, remote commands), Readium Swift for EPUB, XcodeGen
  `project.yml` committed (no hand-edited `.pbxproj`). swift-format + SwiftLint.
- **Android:** Kotlin + Jetpack Compose, Media3 ExoPlayer with a
  MediaLibraryService (background playback, Android Auto), Readium Kotlin.
  ktlint + detekt.
- **Desktop (Windows, macOS, Linux):** Compose Multiplatform Desktop, libmpv
  for playback, OS media-control adapters (SMTC, macOS Now Playing, MPRIS).
  Compose draws its own widgets; that trade-off was accepted for one
  codebase shared with Android.
- **Shared code:** a Kotlin/JVM module in `shared/kotlin` for Android and
  desktop (generated client, sync and cache rules, queue logic). iOS keeps
  its own Swift implementation, checked against the same fixtures in
  `tests/fixtures`. Revisit Kotlin Multiplatform for iOS only if duplicated
  logic becomes a measured maintenance cost.

## Consequences
Best playback integration on every platform. iOS logic is duplicated, which
shared fixtures keep honest. libmpv/FFmpeg must be built and distributed
under LGPL terms (dynamic linking, notices).
