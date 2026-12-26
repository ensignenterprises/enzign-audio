# Google Play listing assets

**Everything under `draft/` is a draft for the owner to approve or replace before
it is uploaded to Play Console.** Phone screenshots are not kept in the repo;
take them from an emulator or phone and upload them in Play Console. Nothing in this folder is built into the app,
and no workflow uploads it.

| File | Play Console field | Spec |
| --- | --- | --- |
| `draft/icon-512.png` | App icon | 512 x 512, 32-bit PNG |
| `draft/feature-graphic-1024x500.png` | Feature graphic | 1024 x 500, 24-bit PNG, no alpha |
| `draft/*.svg` | Sources for the two PNGs | Re-render with `rsvg-convert` |

The art follows the app's Warm palette: near-black `#12100D`, gold `#D9A35B`
and ivory `#F1EBE1`. The mark is Lucide's `audio-lines`, the same glyph the app
uses for "now playing". The title is set in Noto Serif as a stand-in for
Newsreader. The launcher icon in `app/src/main/res` draws the same mark on the
same ground.

## Draft listing text

- **App name:** Enzign Archive
- **Short description (80 characters max):** Play music, listen to audiobooks and read ebooks. No home server required.
- **Full description:**

  Enzign Archive plays the music and audiobooks you own and reads your ebooks
  aloud. Add files to your phone and start listening. No server is needed.

  Browse albums and artists, build playlists, save favorites and set a sleep
  timer. In audiobooks, skip chapters, bookmark with notes, change speed and
  return to your place in each book.

  Open EPUB, PDF and TXT files, highlight and take notes, or listen in
  natural voices that run on your phone, with each word highlighted.

  Have a NAS, home server or spare laptop? Run the free Enzign Archive server
  and play your whole library from it, at home and away. Pair your phone by
  scanning a QR code or pasting an invite link. Download albums, stories and
  playlists to listen without a connection. Each person in your household gets
  their own profile.

  At home, the app connects to your server over a pinned, encrypted connection.
  Away from home, it can reach your server through an encrypted tailcat tunnel.
  If the tunnel uses a relay, its operator can see which devices connect and
  how much data they exchange. Library contents and playback stay encrypted
  between your phone and server. No Enzign account is required. The app has
  no ads or analytics.

  The app and the server are free and open source under the Apache 2.0 license.

## Optional Apple Music paragraph

Place this after the opening paragraph only for a qualified Apple Music build.
Omit it and all provider screenshots when the service is off.

  No music collection yet? Connect Apple Music to search for songs, browse
  albums and playlists, and listen without a home server. You need an Apple
  Music subscription, the Apple Music app for sign-in and an internet
  connection. Enzign Archive does not download Apple Music songs.

## Play Console answers these assets don't cover

- **Privacy policy URL:** https://ensignenterprises.com/apps/enzign-audio/privacy/
  (also linked from More > Privacy policy in the app).
- **Data safety:** Enzign receives no library data or analytics. The app and
  the user's server exchange library data and listening progress over encrypted
  connections. For away-from-home access, a relay can carry the encrypted
  traffic and see device public keys, connection metadata and traffic volume.
  Tailscale operates the default relays. Server owners can configure their own
  relay. Check Play's definitions for the user-run server and for the data
  visible to a relay operator when completing the form.
  When Apple Music is enabled, include direct requests to Apple for access,
  library, storefront, submitted searches, artwork and playback in the review.
  Use the [privacy draft](PRIVACY.md) and [release checklist](RELEASE.md).
  Spotify is excluded from public release.
- **Foreground service:** `mediaPlayback`, for audio that keeps playing with
  the screen off.
- **App access:** reviewers can use the app without a server: Play music on
  this phone adds and plays their own files, and Read books opens books.
  Pairing, household and away-from-home access need a test server or a demo
  video. For Apple Music, explain the companion app and subscription and
  demonstrate a search with an empty library. Do not supply personal credentials.
