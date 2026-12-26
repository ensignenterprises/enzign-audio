# App Store listing

**A draft for the owner to approve or change before it is entered in App Store
Connect.** Nothing here is built into the app, and no workflow uploads it.

- **Name (30 characters max):** Enzign Archive
- **Subtitle (30 characters max):** Your music, books and stories
- **Category:** Music. Secondary: Books.
- **Keywords (100 characters max):** audiobook,player,ebook,epub,reader,narration,nas,self-hosted,flac,offline,library,private
- **Privacy policy URL:** https://ensignenterprises.com/apps/enzign-audio/privacy/
  (also linked from More > Privacy policy in the app).
- **Description:**

  Enzign Archive plays the music and audiobooks you own and reads your ebooks
  aloud. Add files to your iPhone or iPad and start listening. No server is
  needed.

  Browse albums and artists, build playlists, save favorites and set a sleep
  timer.

  In audiobooks, skip chapters, bookmark with notes, change speed and return
  to your place in each book.

  Open EPUB, PDF and TXT files, highlight and take notes, or listen in
  natural voices that run on your device, with each word highlighted.

  Have a NAS, home server or spare laptop? Run the free Enzign
  Archive server and play your whole library from it, at home and away. Pair by
  scanning a QR code. Download albums, stories and playlists to listen without
  a connection. Each person in your household gets their own profile.

  No ads or analytics. No Enzign account is needed. Local playback and
  reading work without a streaming subscription.

  The app and the server are free and open source under the Apache 2.0 license.

## Optional Apple Music paragraph

Place this after the opening paragraph only for a qualified Apple Music build.
Omit it and all provider screenshots when the service is off.

  No music collection yet? Connect Apple Music to search for songs, browse
  albums and playlists, and listen without a home server. Catalog playback
  requires an Apple Music subscription and internet access. Enzign Archive
  does not download Apple Music songs.

## App Store Connect answers

- Review App Privacy against the [privacy draft](../../android/store/PRIVACY.md)
  and [release checklist](../../android/store/RELEASE.md). Check the server,
  relay metadata and optional MusicKit access, searches, artwork and playback
  against Apple's definitions. Spotify is excluded from public release.
- Confirm the encryption exemption in `Info.plist` applies to the final
  binary and linked libraries.
- Reviewers can add and play local files or read a book without signing in.
  Provide a test server or demo video for pairing. For the Apple Music build,
  explain the subscription, demonstrate a search from an empty library and
  show Disconnect and system revocation. Do not supply personal credentials.
- **Screenshots:** a 6.9-inch iPhone and a 13-inch iPad set. They are not kept
  in the repo.
