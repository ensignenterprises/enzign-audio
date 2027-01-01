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

  MUSIC: Albums, artists, playlists, favorites, shuffle, repeat and a sleep
  timer.

  AUDIOBOOKS: Chapters, bookmarks with notes, playback speed, and your place
  saved in every book.

  EBOOKS: Open EPUB, PDF and TXT files, highlight and take notes, or listen in
  natural voices that run on your device, with each word highlighted.

  YOUR OWN SERVER: Have a NAS, home server or spare laptop? Run the free Enzign
  Archive server and play your whole library from it, at home and away. Pair by
  scanning a QR code. Download albums, stories and playlists to listen without
  a connection. Each person in your household gets their own profile.

  PRIVATE: No ads, no analytics and no account. Your library and listening
  history stay on your devices and your server.

  The app and the server are free and open source under the Apache 2.0 license.

## App Store Connect answers

- **App privacy:** Data Not Collected. Library data and progress go only to the
  server the user runs or was invited to, never to Enzign. Away from home, a
  relay can carry the encrypted traffic and see connection metadata; Tailscale
  operates the default relays. Check Apple's definition of data collected by
  third-party partners against that relay before answering. If the user allows
  Apple Music, their library requests and searches go straight to Apple.
- **Microphone:** used only to record a custom narration voice, which stays on
  the device.
- **Encryption:** exempt; `ITSAppUsesNonExemptEncryption` in `Info.plist` says why.
- **Review notes:** No sign-in is needed. Play music on this device adds and
  plays the reviewer's own files, and Read on this device opens a book. Pairing with a
  server needs a test server or a demo video.
- **Screenshots:** a 6.9-inch iPhone (1320 x 2868) and a 13-inch iPad
  (2064 x 2752) set. Run the `store-screenshots` workflow and download its
  artifact within three days. They are not kept in the repo.
