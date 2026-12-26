# 0029. Qualify mobile releases independently of Spotify

Status: Proposed
Date: 2026-12-26

## Context
The public tag path excluded both services. A signed beta with tester
credentials cannot demonstrate what a subscriber will see in the store.
A version tag also publishes the server, so testing a phone must not need one.

## Decision
Extend [0017](0017-streaming-sign-in-in-apps.md) and change the public
signing environment in [0018](0018-ios-beta-releases.md). Keep one version
counter per platform. Build production candidates from main by manual
version input, or from an approved version tag on main. Use separate protected
production environments, the same store identities, and the same internal
destinations. Promote only a tested binary with explicit release approval.

Require an explicit Apple Music choice per production environment. Spotify
is excluded from candidates, including App Remote. A future PR needs Business
approval and explicit permission for the whole product under
[Developer Policy III.5](https://developer.spotify.com/policy), even if each
service has a separate screen. Never combine providers in a tester build.

Keep Android renewal within the existing trust boundary. CI issues a fresh
180-day developer token per signed build. Ship a successor through Play at
least every 90 days. Track the expiry of the version actually **available**
to users and check the deadline weekly. Allow time for review and upgrades.
The app talks only to Apple for this feature. No publisher token server,
per-user secrets in CI, or extra traffic under [0009](0009-privacy-and-bridges.md).

## Consequences
An old installation needs a Play update before expiry. A failed renewal check
requires action even when a newer build is already in internal testing.
The publisher must keep this cadence, monitor workflow delivery and retain
a separate calendar reminder. Approval of this decision and configuration
of protected environments are prerequisites for a public rollout.
