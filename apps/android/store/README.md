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

The art reuses the waveform from the desktop app icon (dark teal `#183633`,
mint `#95F3C8`, one peach bar `#FFC686`) so every platform shares one mark. The
launcher icon in `app/src/main/res` draws the same waveform.

## Draft listing text

- **App name:** Enzign Archive
- **Short description (80 characters max):** Stream music, audiobooks and ebooks from your own home server.
- **Full description:**

  Enzign Archive plays your own collection from the Enzign Archive server you
  run at home, on a NAS, home server or spare laptop. Pair your phone by
  scanning a QR code from the server, then browse albums, artists, audiobooks
  and stories, and read your ebooks.

  Your library stays yours. The app talks only to your own server over an
  encrypted, pinned connection. There are no accounts with us, no ads, no
  analytics and no tracking.

  (Revise this paragraph when away-from-home access lands: tailcat traffic
  can pass through relays that see which devices talk, though not what.)

  You need an Enzign Archive server to use this app. It is free and open
  source under the Apache 2.0 license.

## Play Console answers these assets don't cover

- **Privacy policy URL:** https://ensignenterprises.com/apps/enzign-audio/privacy/
  (also linked from More > Privacy policy in the app).
- **Data safety:** the app sends nothing to the developer. Library data,
  pairing keys and listening position stay on the phone and the user's own
  server. Check Play's definitions before answering: data sent to a server
  the user runs may still count, and away-from-home access adds relays.
- **Foreground service:** `mediaPlayback`, for audio that keeps playing with
  the screen off.
- **App access:** the app needs a paired server, so reviewers of closed or
  production tracks need a test server or a demo video.
