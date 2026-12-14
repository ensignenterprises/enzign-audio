# 0016. Native desktop previews for Windows and Linux

Status: Accepted
Date: 2026-12-13 (proposed 2026-12-12)

## Context
ADR 0005 already picks Compose Desktop and libmpv. Tauri would wrap a web
UI and a second native toolkit would duplicate Kotlin work. Media3 needs
Android. JavaFX Media has narrower codec support and VLC or GStreamer
would introduce a different native stack.

## Decision
Use a separate JVM build with the Android Gradle wrapper, generated client
and shared Kotlin home pairing code. Paste the whole single-use home link
so the HTTPS origin and key pin travel together (ADR 0006). Feed libmpv
through the same authenticated client for seeking. Use Linux MPRIS and
Windows media keys, with full Windows SMTC left on the roadmap.

Package a runtime with jpackage for x86-64 MSI and AppImage. For the
preview, bundle replaceable audio-only LGPL-3.0-or-later libraries from
[mpv_audio_kit libmpv-r27](https://github.com/ales-drnz/mpv_audio_kit/releases/tag/libmpv-r27)
(mpv 0.42.0, FFmpeg 9.0.2). Verify each binary and licenses.zip by SHA-256
at build time. Ship the target's license files and source manifest including
[the build scripts and patches](https://github.com/ales-drnz/libmpv-scripts/tree/49d1845eb1e135ab0650b561d79b00c7d445e105).

Each installer carries the matching source in `licenses/libmpv/<target>/sources/`.
Use the verified r27 manifest for archive hashes. For Git inputs, pin
SHA-256 hashes of commit archives in
[the build list](../../apps/desktop/libmpv-git-sources.sha256), including
the GitHub mirrors of libplacebo and PipeWire and all six libplacebo
submodules. The six pins match the gitlinks in the
[libplacebo tree](https://github.com/haasn/libplacebo/tree/275f7dea27924cdd34ab2e6c20e448b6bc4fab65).
Preserve the scripts and patches at the manifest commit.
Packaging fails if inputs are missing or changed. A bad cache entry is
removed so the next build can retry. GitHub can regenerate tarballs with
different compression. If a checksum changes, compare the contents with
the pinned Git tree before updating the hash. No runtime library downloads.

## Consequences
Shipping the archives costs about 100 MB per package and keeps the source
available wherever the installer is copied, even after CI artifacts expire.
Users need neither Java nor a separate player. Hashes detect changed assets,
but we still trust a third-party build. On 2026-12-13 the owner chose to
accept that trust and keep the pinned prebuilt builds with their source
archives in each installer.

## Alternatives considered
- **Build libmpv from the pinned sources in CI on both platforms.** This
  removes the third-party build from the trust chain but costs CI time and
  maintenance of a cross-platform FFmpeg and mpv toolchain. It remains a
  possible future change and would need a new ADR.
- **Require a compatible LGPL system libmpv on Linux.** System packages vary
  in licensing, configuration and availability, and Windows would still need
  a bundled build.
