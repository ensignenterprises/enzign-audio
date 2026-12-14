# 0017. Sign in to Spotify and Apple Music from the apps

Status: Proposed
Date: 2026-12-14

## Context
Testers who install the Android app without a server see only a QR scanner,
so the app does nothing for them. The owner wants the apps to be the one
place for everything a person listens to, including the streaming services
they already pay for. Without this change, the app is only useful to
someone who already runs a server full of files.

[ADR 0009](0009-privacy-and-bridges.md) already allows bridges to Spotify
and Apple Music through official APIs and SDKs, off until the user
connects them. It names playlist import, and playback "where allowed
(MusicKit on iOS first)". This record decides what an app may do without a
server, which SDKs we take on, and where the credentials live.

## Decision
**The apps work without a server.** First launch shows a welcome screen
with three choices: connect to your server, sign in to Spotify, or sign in
to Apple Music. Any of these can be added later from More.

**Sign-in happens on the device.** The phone talks to the service directly.
Tokens are kept in the platform's secure storage (Android Keystore, iOS
Keychain) and are never sent to the user's server or to us. Signing out
deletes them.

**Spotify**
- Sign in with OAuth 2.0 Authorization Code with PKCE through the system
  browser or Custom Tab. No client secret ships in the app.
- Read the user's playlists, saved tracks and albums through the Web API,
  using the smallest set of scopes these need.
- Play through the Spotify Android SDK (App Remote), which controls the
  Spotify app installed on the phone. This needs Spotify Premium. Without
  Premium or the Spotify app, a tapped song opens in Spotify.
- On iOS, use the Spotify iOS SDK in the same way.

**Apple Music**
- iOS: MusicKit and `ApplicationMusicPlayer`, signed in with the system
  Apple Music authorization.
- Android: Apple's MusicKit for Android SDK (authentication and playback
  through the Apple Music app). This needs an Apple Music subscription.
- The MusicKit developer token is a JWT signed with the publisher's
  MusicKit key. The key never ships in an app. The release workflow signs a
  token valid for the longest period Apple allows (currently six months)
  from the key in a protected GitHub environment, and bakes the token into
  that build. Each release refreshes it, so a build stops being able to
  reach Apple Music if it is more than six months old; the app then says
  so and asks the user to update.

**Mixing with owned files.** Playlist import matches streaming tracks to
the user's own files on their server, as ADR 0009 describes. Matching runs
on the user's devices and server. Streaming tracks play only through the
service's SDK; we never download, cache or convert their audio.

**Dependencies.** The Spotify and Apple MusicKit SDKs are proprietary and
licensed under their providers' terms. They are not GPL, they are
distributed by the providers for exactly this use, and this record
accepts them as an exception under AGENTS.md non-negotiable 5. Each sits
behind a small interface in its own feature module, so a build without
them is possible.

**Before implementing**, check the current developer terms and record
anything that changes this plan in the PR:
- Spotify's Developer Policy on how Spotify content may sit next to other
  content, and its brand rules for buttons and logos.
- Spotify's development-mode user cap and what extended quota requires.
  Until extended quota is granted, only testers added by email in the
  Spotify dashboard can sign in.
- Apple's MusicKit and App Store rules, and the Apple Music identity
  guidelines.

## Consequences
- The app is useful on its own, and a server becomes the way to add your
  own files, family profiles and away-from-home access.
- The publisher must hold a Spotify developer app (client ID and the
  Android package's signing fingerprints) and an Apple Developer Program
  membership with a MusicKit key. These are publisher accounts, never
  per-user setup.
- Spotify playback depends on the Spotify app and Premium, and Apple Music
  on a subscription. The app must explain this when playback isn't
  possible, rather than failing silently.
- ADR 0009's privacy table is unchanged: these are service bridges, off
  until the user signs in. Store privacy labels and Data safety forms must
  list the connected services when this ships.
- Release builds now expire for Apple Music after about six months, which
  is one more reason to keep regular releases.
