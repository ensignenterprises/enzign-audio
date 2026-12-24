# 0007. Signed releases, channels, one-click updates

Status: Accepted. The separate channel metadata and its expiry date are superseded by [0027](0027-updater-for-docker-installs.md).
Date: 2026-12-10

## Context
Updating Local Audio meant SSH-ing into a NAS. Users must be able to update
the server and apps from an Update button, and a bad build must not strand
anyone.

## Decision
- **Channels:** every merge to `main` publishes a **beta** build; a version
  tag publishes **stable**. Users choose their channel (default stable).
- **Artifacts:** multi-arch server images on GHCR, pinned by digest, plus
  signed binary bundles. Signed with Cosign keyless (pinned workflow
  identity) with SBOMs and provenance attestations.
- **Channel metadata** is signed, carries a monotonically increasing version
  number and an expiry date. The updater persists the highest version it
  has trusted for each channel and rejects anything older or expired. This
  stops attackers replaying an old, vulnerable release. Restoring the
  previous local release after a failed update is a separate recovery path
  and does not use channel metadata.
- **Server updates** are run by a separate **updater** helper installed next
  to the server. The media server process never gets Docker or root access.
  An admin's Update button asks the updater over authenticated local IPC to
  verify the release, then: drain writes, snapshot the database, start the
  new version behind a maintenance gate, and probe health (schema, an
  authenticated API call, a Range read). On failure it restores the snapshot
  and the previous version. Steps are journaled so a reboot mid-update
  recovers. Docker Compose ships first; systemd, Windows service and launchd
  adapters follow; NAS app-catalog packages come later.
- **Apps:** iOS update opens the App Store. Android uses Play's flexible
  in-app update. Desktop uses signed update feeds (Sparkle on macOS, MSIX
  on Windows, package repositories on Linux), with beta and stable feeds.
- **Compatibility:** the server reports its build, supported API versions and
  capability flags. Apps degrade gracefully, and tell the user when the
  server is too old.

## Consequences
"Update app" and "Update app + server" are both one tap. Releases need
signing infrastructure and protected environments from day one of
publishing. Every migration must survive the snapshot and restore test.
