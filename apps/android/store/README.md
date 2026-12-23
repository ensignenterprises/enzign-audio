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
- **Short description (80 characters max):** Stream music and audiobooks from home. Read ebooks on your phone.
- **Full description:**

  Enzign Archive plays your own collection from the Enzign Archive server you
  run at home, on a NAS, home server or spare laptop. Pair your phone by
  scanning a QR code or pasting an invite link, then browse albums, artists,
  audiobooks and stories. Read ebooks on your phone with the local bookshelf.

  At home, the app connects to your server over a pinned, encrypted connection.
  Away from home, it can reach your server through an encrypted tailcat tunnel.
  If the tunnel uses a relay, its operator can see which devices connect and
  how much data they exchange. Library contents and playback stay encrypted
  between your phone and server. No Enzign account is required. The app has
  no ads or analytics.

  Streaming your library requires an Enzign Archive server. The server is free
  and open source under the Apache 2.0 license.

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
  A build with Spotify or Apple Music keys also sends the user's sign-in and
  library requests to that service once they sign in (ADR 0017), so the form
  must list each service the build includes.
- **Foreground service:** `mediaPlayback`, for audio that keeps playing with
  the screen off.
- **App access:** reviewers can use the app without a server: Play music on
  this phone adds and plays their own files, and Read books opens books.
  Pairing, household and away-from-home access need a test server or a demo
  video. Spotify
  sign-in works without a server, but only for accounts on the Spotify app's
  tester list while it is in development mode.
