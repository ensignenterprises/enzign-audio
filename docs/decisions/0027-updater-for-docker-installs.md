# 0027. The updater for Docker installs, and updating the apps

Status: Proposed
Date: 2026-12-24

## Context
ADR 0007 decided on an Update button, run by a helper beside the server. Since
then the server image is published to GHCR and signed on every merge. Building
the helper settles what 0007 left open, and changes two of its details.

## Decision
- **A second container, off unless chosen.** `updater` is a service in
  `compose.yaml` behind the `updates` profile. `.env.example` turns it on and
  says what it does and how to turn it off. It holds the Docker socket, which
  amounts to root on the host, so it does nothing but update this one Compose
  project and has no network port.
- **The server only asks.** Both containers share a volume with a Unix socket
  that only the server's user can open and only the updater can replace. The
  server can ask for the status, a check, or the install of the version on
  offer. It can't name an image. Only admins reach this through the API.
- **What is trusted.** The updater resolves the channel's tag to a digest and
  has Cosign check that `server-release.yml` in this repository signed that
  digest: from `main` for beta, from the tag of the same version for stable.
  The version comes from the signed image itself. An offer older than the
  running server, or than the newest version ever trusted on that channel, is
  refused. This replaces 0007's separate channel metadata.
- **No expiry date.** 0007 wanted metadata that expires, so nobody can hide new
  releases. It would need a job that signs again every few days, and a missed
  run would stop every update. Someone who controls GHCR could therefore hold
  an update back, but not install anything old or foreign. The apps show when
  the server last checked.
- **Installing.** Download, stop the server, back up the database, then start
  the new version in a trial container without network ports or remote access.
  Once it answers with the right version, reads the library and serves part of
  a file, the real server starts on it. Any failure puts back the old image and
  the backup. Each step is journaled, so the updater deals with an update that a
  reboot cut off when it starts again.
- **A database that people used is never replaced.** The updater remembers the
  server's last start. If the server started again without it, by hand or at
  boot, the updater keeps that server and its data, whatever version it is. If
  that server doesn't answer, the updater keeps trying to start it and leaves
  the decision to restore the backup to a person.
- **Images keep their local name.** The updater gives the verified image the
  name `IMAGE` already has in `.env`. It never edits `.env` or `compose.yaml`,
  so a server that needs new Compose settings must also run without them.
- **Checks happen when an admin opens the app,** at most every six hours. They
  go to GHCR, and to Sigstore's public server for its current signing roots.
  This adds Sigstore to the "Update checks" row of ADR 0009.
- **Apps.** Android uses Google Play's in-app update library. It is not open
  source (Play Core Software Development Kit Terms of Service), and is accepted
  here because only Play can update an app it installed. iOS apps can't update
  themselves, so the app opens TestFlight or the App Store. Desktop apps wait
  for signed feeds.

## Consequences
Updating needs no shell after the first install. Existing installs have to add
the updater once. Anyone who takes over the media server can start a genuine
update but gains no access to Docker. Anyone who takes over the release
workflow can reach every server that updates, so changes to it need care.
