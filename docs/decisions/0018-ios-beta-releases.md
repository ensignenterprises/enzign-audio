# 0018. Release iOS betas like Android betas

Status: Accepted
Date: 2026-12-14

## Context
ADR 0011 planned an `app-store` GitHub environment for the App Store Connect
API key, and a TestFlight upload on every merge to `main` that changes the
iOS app. Since then, Android shipped its beta pipeline: an `android-beta`
environment that deploys from `main` only, and a release workflow that runs
when started by hand or on a `v*` tag, with the run number as the build
number. The owner wants both apps released the same way, and has created an
`ios-beta` environment with the secrets `ASC_KEY_ID`, `ASC_ISSUER_ID`,
`ASC_PRIVATE_KEY` and `APPLE_TEAM_ID`.

Cloud-managed signing lets `xcodebuild -exportArchive
-allowProvisioningUpdates` create the distribution certificate and App
Store profile through the API key, so nothing is stored but the key.
Apple allows this only for API keys with the Admin role. An App Manager key
can upload builds but can't use cloud-managed distribution certificates.

## Decision
This supersedes ADR 0011's environment name and upload triggers. The rest of
ADR 0011 stands.
- The API key lives in the `ios-beta` environment, which deploys from
  `main` only. Pull requests never see it.
- `ios-release.yml` runs when started by hand or on a `v*` tag, like
  `android-release.yml`. Merges to `main` don't upload by themselves.
- The build number is the workflow's run number, which only grows. The
  version is `MARKETING_VERSION` in `apps/ios/project.yml`, or the tag's
  version on a tag run.
- The workflow archives unsigned, then exports with automatic signing,
  `-allowProvisioningUpdates` and the key's authentication flags, method
  `app-store-connect` and destination `upload`. No `.p12` or profile is
  kept in the repo or in secrets.
- The key must have the Admin role, the least role that permits
  cloud-managed distribution certificates.
- Pull requests get a real build check without secrets: an unsigned
  Release build for iOS devices and the unit tests on an iPhone simulator.

## Consequences
A beta reaches TestFlight only when someone runs the workflow or pushes a
tag, which matches Android and spends no macOS time on merges that don't
need a build. Renaming the workflow resets its run number, so a renamed
workflow must start above the last uploaded build number. Tag runs need
the `ios-beta` environment to allow `v*` tags as well as `main`.
