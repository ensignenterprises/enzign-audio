# Mobile privacy disclosures

Draft for the website owner and both store forms. Verify the shipped SDKs and
local requirements before publication. Add the publisher's current privacy
contact, effective date and support link. Remove the Apple Music section for
builds where the integration is unavailable.

## What happens to your data

Enzign Archive works without an Enzign account. We do not run a service that
collects your library, listening history or reading notes. The app has no ads,
analytics or remote logging.

**On your device.** The app uses files you select to build a local library.
It saves playback queues, progress, bookmarks, notes and settings so you can
come back to them. Read-aloud voices run on the device. Camera access is
optional for scanning a pairing code. Local network access lets the app
reach a server you choose.

**If you pair with a server.** The app exchanges credentials, library
requests, selected uploads, playback and reading progress and shared changes
with that server over encrypted connections. The server may belong to
someone who invited you. Its administrator controls the server and backups.
When away from home, encrypted traffic may pass through a relay. The relay
operator can see connection information such as addresses, device public
keys and traffic volume. It cannot read the library contents in the tunnel.
Tailscale operates the default relays. A server owner can configure others.

**If you connect Apple Music.** Your device communicates with Apple to check
access, list your library, find your storefront, search for the words you
submit, load artwork and play songs. Apple receives service requests and
can process account, playback and connection information under
[Apple's privacy policy](https://www.apple.com/legal/privacy/).
These requests do not go to Enzign or your paired server. Apple Music audio
is never added to Enzign Archive downloads or used for narration.

**Controls and retention.** You can remove local items and saved pairings
in the app. Removing a pairing does not erase data on the server. Ask the
administrator about server copies. Keep independent copies of your files
before uninstalling. On iOS, Disconnect clears the app's Apple Music state
on that device. Revoke permission separately in Settings under Privacy &
Security, Media & Apple Music. On Android, Sign out clears the saved sign-in
and the player's copy. Check for a storage error and retry if needed.
Manage provider access and account data with Apple. Disconnecting does not
cancel a subscription or erase data held by Apple.

## Store review evidence

- Compare the [App Store definitions](https://developer.apple.com/app-store/app-privacy-details/)
  and [Play Data safety guidance](https://support.google.com/googleplay/android-developer/answer/10787469)
  with both installed builds. Review service providers and included SDKs,
  optional use, user-directed transfers, retention, account linkage, encryption,
  deletion and purpose for each flow. Record the basis for any exemption.
  Do not infer a blanket zero-collection answer from the absence of analytics.
- Check search history, product interactions, identifiers, user content and
  network metadata where applicable. Confirm the SDK versions, provider
  documentation and store answers agree. Review Apple's merged privacy report
  and required-reason declarations. The source manifest alone cannot establish
  what a third party retains.
- Check iOS device-only Keychain items and backup exclusion of listening
  history, pending annotations, reading IDs and spoken positions after a beta
  upgrade. Previously made backups are outside the app's control.
- Verify Android Keystore sealing and the exact MusicKit SDK's additional
  app-private preferences copy. Check the filename against the backup and
  transfer exclusions, and test deletion after restart, expiry and revocation.
  Do not claim all third-party preferences are Keystore-encrypted.
- Check that opening local books and music sends nothing to streaming
  providers. Verify no provider tokens, titles, search terms, server paths or
  notes appear in logs, notification diagnostics or support attachments.
  Use synthetic accounts and content for recording demonstrations.
- A later Spotify release needs a fresh review of provider processing, scopes,
  revocation, account data and the public policy before distribution.
