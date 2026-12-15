# 0011. Build, sign and test iOS without a Mac

Status: Accepted. The signing environment and TestFlight triggers are superseded by [0018](0018-ios-beta-releases.md).
Date: 2026-12-10

## Context
The owner has no Mac and develops on Linux (sometimes Windows). iOS apps
still need Xcode on macOS to compile, sign and run the simulator. The repo
is public, so GitHub's standard hosted macOS runners are free for it. The
Apple Developer Program membership includes TestFlight and 25 compute hours
a month of Xcode Cloud. The target is no recurring infrastructure cost
beyond the Apple and Google developer memberships. iOS should not wait for
Android.

## Decision
- **GitHub Actions is the iOS build system.** A job on a standard hosted
  macOS runner generates the project with XcodeGen (ADR 0005), builds, and
  runs unit and UI tests on an iPhone simulator and an iPad simulator.
  It never uses larger (paid) macOS runners.
- **macOS minutes go only where macOS is needed.** The iOS job runs when
  `apps/ios/`, `api/`, `transport/`, `tests/fixtures/` or its workflow
  changes, and on release tags. Everything platform-independent runs on
  Linux:
  - The app's logic (API client, queue, progress and sync rules) lives in a
    Swift package that doesn't import Apple UI or media frameworks. Its
    tests run on Linux with the swift.org toolchain, against the same
    fixtures as Android (ADR 0005).
  - Contract client generation and drift checks run on Linux.
  - Only the SwiftUI layer, AVFoundation playback, the `transport/` build
    for iOS and the simulator tests need macOS.
  PR workflows cancel superseded runs. Caches stay small, and test results
  are kept only briefly, for debugging from Linux.
- **Signing without local certificates.** An App Store Connect API key with
  the least role that permits cloud-managed signing is stored as secrets in
  a protected GitHub environment, `app-store`. The archive step uses
  automatic signing with that key (`-allowProvisioningUpdates` and the
  key's authentication flags), so no `.p12` or provisioning profile is kept
  in the repo, on a laptop or in CI secrets. Only workflows on `main` and
  release tags can use the environment; pull requests from forks never see
  it. The key can be revoked in App Store Connect at any time.
- **TestFlight is the device lab.** Merges to `main` that change the iOS
  app upload a build to TestFlight with the same API key; release tags
  upload the stable candidate. The owner's iPhone and iPad install builds
  as internal testers, which needs no App Review. The app is universal
  (iPhone and iPad). Physical-device checks (ADR 0006) happen there.
- **Xcode Cloud is an optional second builder,** not a required check. It
  spends the included hours, not money. Its first-time setup may need Xcode
  on a Mac to connect the repository and create the first workflow. If App
  Store Connect on the web can't complete that, we skip Xcode Cloud until a
  Mac is available for a one-time setup; GitHub Actions alone is enough.
- **Android stays on Linux:** builds, unit tests and emulator tests run on
  Linux runners. Android and iOS are built in parallel milestones.

## Consequences
iOS work happens from Linux or Windows: edit Swift, run the Swift package
tests locally, push, and read simulator results and screenshots from CI.
SwiftUI previews and interactive simulator debugging aren't available
without a Mac, so UI changes rely on CI screenshots and TestFlight. If the
repo ever becomes private, macOS minutes stop being free, and this decision
must be revisited. TestFlight crash reports and feedback go to Apple only
from testers who send them. They must never contain library content,
following ADR 0009.
