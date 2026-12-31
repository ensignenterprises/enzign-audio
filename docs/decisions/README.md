# Decision records

Each file records one significant decision: its context, what we chose and
what follows from it. Format: [Michael Nygard's ADRs](https://cognitect.com/blog/2011/11/15/documenting-architecture-decisions).

- Number files `NNNN-short-title.md`, starting from the next free number.
- Status is one of: `Proposed`, `Accepted`, or `Superseded by NNNN`.
- Accepted records are never rewritten. To change one, add a new record
  and update only the old record's status line.
- Write one for: new top-level directories, new languages or frameworks,
  contract or storage strategy, changes to anything in
  [AGENTS.md § Non-negotiables](../../AGENTS.md#non-negotiables), and any choice
  a later contributor would otherwise reverse by accident.

| # | Decision | Status |
| --- | --- | --- |
| [0001](0001-record-decisions.md) | Record decisions as ADRs | Accepted |
| [0002](0002-repository-layout.md) | One monorepo with a fixed layout | Accepted |
| [0003](0003-server-go-modular-monolith.md) | Go modular monolith with SQLite | Accepted |
| [0004](0004-api-contract-openapi.md) | OpenAPI 3.1 contract, generated code | Accepted |
| [0005](0005-native-clients.md) | Native apps: SwiftUI, Kotlin/Compose | Accepted |
| [0006](0006-connectivity-tailcat.md) | Pair and connect over tailcat | Accepted |
| [0007](0007-updates-and-releases.md) | Signed releases, channels, one-click updates | Accepted; partly superseded by 0027 |
| [0008](0008-optional-workers.md) | Optional workers over one pull protocol | Accepted |
| [0009](0009-privacy-and-bridges.md) | Privacy promise and service bridges | Accepted |
| [0010](0010-license-and-identifiers.md) | Apache-2.0 and permanent identifiers | Accepted |
| [0011](0011-ios-builds-without-a-mac.md) | Build, sign and test iOS without a Mac | Accepted; partly superseded by 0018 |
| [0012](0012-local-admin-socket.md) | Administer the server through a local socket | Accepted |
| [0013](0013-migrate-from-local-audio.md) | Reach parity with Local Audio, then migrate | Accepted |
| [0014](0014-library-folders-from-apps.md) | Choose library folders from the apps | Proposed |
| [0015](0015-away-from-home-access.md) | Away-from-home access: embedded tailcat, home first, owner approval | Proposed |
| [0016](0016-desktop-packages.md) | Native desktop previews for Windows and Linux | Accepted |
| [0017](0017-streaming-sign-in-in-apps.md) | Sign in to Spotify and Apple Music from the apps | Accepted |
| [0018](0018-ios-beta-releases.md) | Release iOS betas like Android betas | Accepted |
| [0019](0019-profiles-on-one-device.md) | Several profiles on one device, and invites from the apps | Accepted |
| [0020](0020-one-engine-and-shared-apps.md) | One library engine and shared app screens | Accepted |
| [0021](0021-on-device-ebook-narration.md) | On-device ebook narration with Kokoro | Accepted; partly superseded by 0028 |
| [0022](0022-voice-cleanup.md) | Clean up old speech recordings on the server | Accepted, partly superseded by 0023 |
| [0023](0023-gentler-voice-cleanup.md) | Clean voices without cutting into words | Accepted |
| [0024](0024-saved-audio-on-the-device.md) | Keep played audio and library lists on the device | Accepted |
| [0025](0025-offline-downloads.md) | Offline downloads are files each app keeps for itself | Proposed |
| [0026](0026-smaller-copies-away-from-home.md) | Smaller copies of lossless music away from home | Accepted |
| [0027](0027-updater-for-docker-installs.md) | The updater for Docker installs, and updating the apps | Accepted |
| [0028](0028-natural-pacing-for-narration.md) | Read books aloud without halts | Accepted |
| [0029](0029-custom-narration-voices.md) | Custom narration voices made on the device | Accepted |
| [0030](0030-windows-server-and-setup-page.md) | A Windows server that people set up in a page | Accepted |

## Template

```markdown
# NNNN. Title

Status: Proposed
Date: YYYY-MM-DD

## Context
What forces are at play, and why we need to decide now.

## Decision
What we will do, stated plainly.

## Consequences
What becomes easier, what becomes harder, and what we must now do.
```
