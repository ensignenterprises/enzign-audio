# Mobile release checklist

Use this for each proposed App Store and Google Play release. Keep a private
record of the commit, workflow runs, binary identifiers, devices, OS versions,
test results and reviewers. Use synthetic fixtures and redact diagnostic data.
An unchecked item needs evidence before public rollout.

## Candidate and access

- [ ] The owner has accepted the production controls decision in ADR 0029.
  Require the GitHub Actions `gate` on the integrated main commit. Archive
  the unsigned device build, simulator results and dependency review outcome.
  Confirm no unresolved security alerts relevant to the shipped code.
- [ ] Protect `ios-production` and `android-production` with required reviewers,
  no self-approval and deployments restricted to main and approved release
  tags on main. Restrict both beta environments to main. Remove signing
  credentials from repository-wide and development settings. Use narrowly
  scoped production access, separate from beta access. Preserve the existing
  store registration and signing continuity.
- [ ] Both apps use `com.ensignenterprises.audio`. Confirm current build floors
  in the stores and compare with **each workflow's next run number**, including
  failed runs and intervening betas. The first stable marketing version is
  proposed as **1.0.0**. Use a new run for a new binary. Do not reuse a number.
- [ ] After approval to build, dispatch `ios-release` and `android-release` from
  the tested main commit with `candidate_version` set. Empty input produces
  a beta. No tag is needed. A tag also affects server releases. Send the
  candidates only to TestFlight and Play internal testing. Verify processing,
  version, signing identity, release configuration and exact service choices
  on the installed binaries. Save matching dSYMs and R8 mapping privately.
- [ ] On Apple, check App ID, team, MusicKit App Service, distribution signing
  and the protected App Store Connect key's access. Review the archived
  privacy manifest, required-reason APIs, encryption classification and
  camera, library and local network permission text.
- [ ] On Play, verify App Signing and upload certificate fingerprints separately,
  internal-track service account access, AAB signature, supported ABIs,
  current target SDK, native 16 KB page support, size and foreground playback
  declaration. Check release minification, backup and device transfer rules.
  Confirm the custom telemetry-disabled narration runtime in the actual build.

## Streaming decisions

- [ ] Set `APPLE_MUSIC_ENABLED` explicitly in each production environment.
  Use `true` for the intended Apple Music release only after configuring
  [MusicKit](https://developer.apple.com/musickit/). Check the permissions,
  provider attribution, artwork, explicit labels and identity guidelines.
  If a platform ships without it, remove its listing paragraph, screenshots
  and review steps and reassess whether the release meets the product goal.
- [ ] Android needs the official SDK in the approved private repository,
  read-only access, verified `MUSICKIT_SDK_SHA256` for both AARs and the
  MusicKit signing key, key ID and team configured in the protected environment.
  Only the expiring developer token belongs in the app. Compare its UTC
  deadline with the run summary. Never copy a key or bearer token into an issue.
- [ ] Assign a renewal owner and backup. When the first Apple-enabled build
  becomes public, set repository variables `ANDROID_MUSICKIT_LIVE=true` and
  `ANDROID_MUSICKIT_EXPIRES=YYYY-MM-DD` for the publicly available build.
  Run `musickit-renewal`, route weekly failures to both maintainers and set
  a separate reminder. Ship a refreshed build at least every 90 days.
  Keep the earliest deadline during phased rollout. Advance it only when
  the successor is available to everyone. Old builds need a Play update
  before the 180-day token expires. Check the 30-day warning and expired
  sign-out path with synthetic dates.
- [ ] Confirm Spotify controls, callbacks and App Remote are inactive in
  production. Do not advertise Spotify. Leave `SPOTIFY_TESTING_ENABLED`
  off unless testing is authorized in a separate beta with Apple Music off.
  The [Business application](https://developer.spotify.com/business) requires
  a registered organization, public product, verification and a technical
  use-case review. Obtain explicit written approval for coexistence under
  the [Developer Policy](https://developer.spotify.com/policy), especially
  III.5 and III.7, before considering a separate enabling change.
- [ ] For that future change, recheck approved endpoints and quotas, Premium
  and commercial-use restrictions, the installed Spotify app, platform IDs,
  signing fingerprints and exact registered redirect. Use PKCE, no client
  secret, and review `playlist-read-private`, `playlist-read-collaborative`,
  `user-library-read` and `app-remote-control`. Confirm metadata, artwork,
  attribution, links, revocation and deletion. Never mix or overlap streams.

## Device acceptance

Run the matrix on the installed candidates, including a supported older OS
and a current OS, an iPad and a lower-memory Android phone. Record a result
per platform. Automated tests use synthetic local media, fake providers and
local relays only. Real subscription and carrier checks are manual and require
the account holder's consent. Never retain protected audio.

| Area | Pass criteria |
| --- | --- |
| Welcome and failures | A clean install with no server, no files and no camera or LAN grant can reach Apple Music when configured, import an ebook or choose local playback. Cancel and deny each prompt. A disabled or unreachable provider never blocks another path. |
| Apple Music | Try an empty and a populated library, missing Android companion app, declined access, non-subscriber, lapsed subscription, rate limit and offline retry. Submit a search, play one result, browse multiple pages, open albums and private playlists, play and shuffle. Revoke, disconnect, relaunch and reconnect. Confirm stale results and playback disappear. |
| Music and controls | Import individual files and a large folder, handle duplicates, unsupported files, interrupted imports and low storage. Check edits, queue order, next, previous, repeat, shuffle, sleep timer and restore. Switch between music, stories, streaming and narration. Only one player is audible. |
| Routes and background | Test Bluetooth and wired play, pause, skip, unplug, route loss, calls, audio focus and lock-screen controls. Lock, suspend, resume and switch networks. Verify metadata, pause on route loss, no unsolicited restart and no stuck notification or wake lock. |
| Stories and offline | Seek across chapters and parts, bookmark with notes, change speed, stop and restore progress. Interrupt a download, resume and verify a complete copy. Cold launch offline with cleanup enabled, play an unheard part, seek and advance. Switch cleanup off. Reconnect and check progress sync. |
| Books | Import synthetic EPUB, PDF and TXT, including malformed input. Check highlights, notes, last page and pending shared changes. Narrate offline, switch voices, skip sentences, lock the screen, reconnect headphones and verify timing and resume. |
| Pairing and profiles | Pair by QR and invite. Reject bad pins, expired codes and revoked devices. Approve while closed, reopen after 24 hours and switch profiles. Check device unlock, admin actions, member restrictions, isolated history and downloads, and remote to home reconnection. |
| Upgrade and privacy | Install over a populated prior store beta without uninstalling. Compare files, queues, bookmarks, positions, pending notes, household access, credentials and downloads after restart and sync. Check backup exclusions, disk-full recovery, logout and logs. Verify a forward recovery build reads the migrated state before rollout. |
| Accessibility and performance | Use VoiceOver and TalkBack, largest text, high contrast and reduced motion. Check focus, labels, touch targets, errors and keyboard dismissal. Measure cold start, scrolling, memory, heat and battery during long playback and narration against the prior build. Investigate regressions. |

## Submission and recovery

- [ ] Review symbolicated TestFlight crashes, feedback, playback failures and
  Android vitals, ANRs and pre-launch reports for the exact builds. Reproduce
  with synthetic data, add regressions and repeat affected rows on any rebuild.
- [ ] Verify the [privacy policy](https://ensignenterprises.com/apps/enzign-audio/privacy/)
  loads publicly from both installed apps. Review [disclosures](PRIVACY.md),
  [App Store text](../../ios/store/README.md) and [Play text](README.md).
  Match screenshots, age ratings, support URL, reviewer instructions, third-party
  notices and both store forms to the actual features and SDK versions.
- [ ] Obtain explicit owner approval before submission, tagging or public
  rollout. Promote only the tested binaries. Monitor store diagnostics and
  support reports without adding telemetry. Pause a phased release for data
  loss, security or playback regressions. Preserve local data, ship a corrected
  higher build and recheck upgrades. Never recommend uninstalling to recover.

## Draft release notes

Enzign Archive brings music, audiobooks and ebooks together on your device.
Import your files, save bookmarks and listen to books read aloud offline.
Pair an optional home server for household libraries and offline downloads.

Include the following only for a confirmed Apple Music build.

Search Apple Music and play songs, albums and playlists without a home server.
Catalog playback requires an Apple Music subscription. On Android, install
the Apple Music app to sign in.
